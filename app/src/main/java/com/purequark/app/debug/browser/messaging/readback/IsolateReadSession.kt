package com.purequark.app.debug.browser.messaging.readback

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import com.purequark.app.debug.browser.BrowserProbeBridge
import com.purequark.app.debug.browser.BrowserProbeServer
import com.purequark.app.debug.browser.BrowserProbeTargets
import com.purequark.app.debug.browser.messaging.MessageProbePolicy
import com.purequark.app.debug.browser.messaging.MessageProbeRegistration
import java.util.concurrent.Executors

/** Manual dedicated UC fixture. Reuses verified SDK result callbacks, with bounded lifetime. */
internal class IsolateReadSession(
    private val activity: Activity, private val container: LinearLayout, private val status: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "PureQuark-IsolateReadSetup").apply { isDaemon = true } }
    private val token = MessageProbePolicy.random()
    private val key = MessageProbePolicy.random()
    private val report = IsolateReadReport()
    private var server: BrowserProbeServer? = null
    private var target: BrowserProbeTargets? = null
    private var registration: MessageProbeRegistration? = null
    private var flow: IsolateReadFlow? = null
    private var started = false
    private var closed = false
    private val bridge = BrowserProbeBridge(token, { stage, data -> main.post {
        if (!closed) try { flow?.page(stage, data) } catch (error: Throwable) { fail(error) }
    } }, 96)

    fun start() {
        if (started || closed) return
        started = true
        status("正在验证隔离队列原生读回、子frame边界及重载。请等待约 15～30 秒。")
        io.execute {
            val result = runCatching { BrowserProbeServer(token, IsolateReadPages::html, IsolateReadPages.ROLES, 96) }
            main.post { if (closed) result.getOrNull()?.close() else result.fold(::open, ::fail) }
        }
    }

    private fun open(local: BrowserProbeServer) {
        server = local
        try {
            val uc = BrowserProbeTargets(activity).also { target = it }
            report.log("CORE", uc.versions())
            report.log("BRIDGE", uc.bindBridge(bridge))
            val scripts = MessageProbeRegistration(activity, token).also { registration = it }
            scripts.apply(IsolateReadScripts.install(token, local.port, key), IsolateReadPages.ROLES.map {
                IsolateReadScripts.url(token, local.port, it)
            })
            report.log("REGISTERED", "timing=t0 world=1 frames=all guard=exact_fixture hostRequests=false")
            val runner = IsolateReadFlow(uc, main, token, local.port, key, report, scripts::close, ::finish).also { flow = it }
            container.addView(uc.view, LinearLayout.LayoutParams(-1, -1))
            main.postDelayed({ if (!closed) try { runner.start() } catch (error: Throwable) { fail(error) } }, 500)
            main.postDelayed({ if (!closed) { report.error("session_timeout", IllegalStateException()); finish() } }, 45000)
        } catch (error: Throwable) { fail(error) }
    }

    private fun finish() {
        if (closed) return
        val summary = report.summary()
        report.log("HTTP", server?.statistics() ?: "unavailable")
        close()
        status("隔离回调队列采样结束，请导出完整日志。无需再点“输出汇总”。\n$summary")
    }

    private fun fail(error: Throwable) {
        report.error("session", error)
        finish()
    }

    fun close() {
        if (closed) return
        closed = true; flow?.close(); main.removeCallbacksAndMessages(null)
        var removed = true; var destroyed = true
        try { registration?.close() } catch (_: Throwable) { removed = false }
        bridge.close()
        target?.let { uc ->
            container.removeView(uc.view)
            uc.close { _, success, _ -> if (!success) destroyed = false }
        }
        server?.close(); io.shutdownNow()
        flow = null; target = null; registration = null; server = null
        report.log("CLOSED", "removeRequested=$removed webviewCallsSucceeded=$destroyed serverClosed=true")
    }
}
