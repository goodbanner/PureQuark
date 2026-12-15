package com.purequark.app.debug.browser.messaging

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import com.purequark.app.debug.browser.BrowserProbeBridge
import com.purequark.app.debug.browser.BrowserProbeBridgeHook
import com.purequark.app.debug.browser.BrowserProbeServer
import com.purequark.app.debug.browser.BrowserProbeTargets
import java.util.concurrent.Executors

/** Two fresh-document rounds: isolated messages, page forgery, duplicate and stale replay. */
internal class MessageProbeSession(
    private val activity: Activity,
    private val container: LinearLayout,
    private val status: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "PureQuark-MessageSetup") }
    private val token = MessageProbePolicy.random()
    private val report = MessageProbeReport()
    private val replies = ReplyProbe(report::log).also { report.replies = it }
    @Volatile private var generation = 0
    private var policy: MessageProbePolicy? = null
    private var server: BrowserProbeServer? = null
    private var uc: BrowserProbeTargets? = null
    private var registration: MessageProbeRegistration? = null
    private var detachConsole: (() -> Unit)? = null
    private var previousMessage: String? = null
    private var closed = false
    private var started = false
    private var sampling = false
    private val bridge = BrowserProbeBridge(token, { stage, data ->
        main.post {
            if (!closed) {
                report.page(generation, stage, data)
                if (!sampling && report.ready.containsAll(MessageProbePages.ROLES)) {
                    sampling = true
                    val expected = generation
                    main.postDelayed({ if (!closed && generation == expected) sample(expected) }, 1000)
                }
            }
        }
    })

    fun start() {
        if (started || closed) return
        started = true
        status("正在准备隔离消息验证…")
        io.execute {
            val result = runCatching { BrowserProbeServer(token, { role, key, port ->
                MessageProbePages.html(role, key, port, generation)
            }, MessageProbePages.ROLES, 128) }
            main.post { if (closed) result.getOrNull()?.close() else result.fold(::open, ::fail) }
        }
    }

    private fun open(local: BrowserProbeServer) {
        server = local
        try {
            val target = BrowserProbeTargets(activity).also { uc = it }
            report.log("CORE", target.versions())
            report.log("BRIDGE", target.bindBridge(bridge))
            detachConsole = BrowserProbeBridgeHook.observeConsole(target.webView) { message ->
                if (closed || message.message()?.startsWith(MessageProbeScripts.prefix(token)) != true) false
                else {
                    main.post { if (!closed) policy?.let { report.console(it, message) } }
                    true
                }
            }
            report.log("CONSOLE", "installed=true owner=owned_client payload=redacted")
            registration = MessageProbeRegistration(activity, token)
            container.addView(target.view, LinearLayout.LayoutParams(-1, -1))
            main.postDelayed({ if (!closed) {
                report.log("TIMEOUT", "generation=$generation"); close(); status("消息验证超时，请导出日志。\n${report.text()}")
            } }, 45000)
            next()
        } catch (error: Throwable) { fail(error) }
    }

    private fun next() {
        if (closed) return
        if (++generation > 2) { close(); status("消息验证结束，资源已释放。\n${report.text()}"); return }
        sampling = false
        report.begin(generation)
        replies.begin()
        val current = MessageProbePolicy(token, generation, checkNotNull(server).port).also { policy = it }
        try { checkNotNull(registration).apply(current) } catch (error: Throwable) { fail(error); return }
        val expected = generation
        main.postDelayed({
            if (!closed && generation == expected) {
                try { checkNotNull(uc).load(checkNotNull(server).url) } catch (error: Throwable) { fail(error); return@postDelayed }
                main.postDelayed({ if (!closed && generation == expected && !sampling) { sampling = true; sample(expected) } }, 9000)
            }
        }, 500)
        status("正在验证隔离消息第 $generation/2 轮…\n${report.text()}")
    }

    private fun sample(expected: Int) {
        try {
            val target = checkNotNull(uc)
            report.log("HTTP", "generation=$generation ${checkNotNull(server).statistics()}")
            target.evaluate("all", MessageProbeScripts.inspect()) { }
            val replay = listOfNotNull(report.firstMessage, previousMessage)
            report.log("REPLAY", "generation=$generation current=${report.firstMessage != null} stale=${previousMessage != null}")
            target.evaluate("main", "window.__pqReplayStarted=true;\n" + MessageProbeScripts.replay(token, replay)) { }
            replies.native(checkNotNull(policy), target)
            later(expected, 300) { replies.encrypted(checkNotNull(policy), target) }
            later(expected, 1200) { replies.negative(checkNotNull(policy), target) }
            later(expected, 2200) { target.evaluate("all", MessageProbeScripts.inspect()) { } }
            later(expected, 2600) {
                report.summary(generation); replies.summary(generation); previousMessage = report.firstMessage; next()
            }
        } catch (error: Throwable) { fail(error) }
    }

    private fun later(expected: Int, delay: Long, action: () -> Unit) {
        main.postDelayed({ if (!closed && generation == expected) {
            try { action() } catch (error: Throwable) { fail(error) }
        } }, delay)
    }

    private fun fail(error: Throwable) {
        report.log("FAILED", "type=${(error.cause ?: error).javaClass.simpleName}")
        close(); status("消息验证未完成，请导出日志。\n${report.text()}")
    }

    fun close() {
        if (closed) return
        closed = true; main.removeCallbacksAndMessages(null)
        var removed = true; var detached = true
        try { registration?.close() } catch (_: Throwable) { removed = false }
        try { detachConsole?.invoke() } catch (_: Throwable) { detached = false }
        bridge.close(); uc?.let { container.removeView(it.view); it.close() }; server?.close(); io.shutdownNow()
        policy = null; previousMessage = null; report.clearPayload(); replies.close()
        report.log("CLOSED", "removeRequested=$removed consoleDetached=$detached webviewReleased=true serverClosed=true tampermonkey=not_tested")
    }
}
