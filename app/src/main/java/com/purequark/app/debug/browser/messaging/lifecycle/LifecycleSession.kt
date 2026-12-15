package com.purequark.app.debug.browser.messaging.lifecycle

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import com.purequark.app.debug.browser.BrowserProbeBridge
import com.purequark.app.debug.browser.BrowserProbeBridgeHook
import com.purequark.app.debug.browser.BrowserProbeServer
import com.purequark.app.debug.browser.BrowserProbeTargets
import com.purequark.app.debug.browser.messaging.MessageProbePolicy
import com.purequark.app.debug.browser.messaging.MessageProbeRegistration
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeLifecycleProbe
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeTwinProbe
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeTwinScripts
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeDisposeWindow
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeRouteProbe
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeRouteScripts
import org.json.JSONObject
import java.util.concurrent.Executors

/** Manual-only owned WebView; no access to ordinary tabs or extension privileges. */
internal class LifecycleSession(
    private val activity: Activity,
    private val container: LinearLayout,
    private val status: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "PureQuark-LifecycleSetup") }
    private val token = MessageProbePolicy.random()
    private val report = LifecycleReport()
    private var server: BrowserProbeServer? = null
    private var uc: BrowserProbeTargets? = null
    private var ledger: LifecycleLedger? = null
    private var registration: MessageProbeRegistration? = null
    private var detachConsole: (() -> Unit)? = null
    private var nativeProbe: NativeLifecycleProbe? = null
    private var twins: NativeTwinProbe? = null
    private var routeProbe: NativeRouteProbe? = null
    private val routeCapability = MessageProbePolicy.random()
    private var messages = 0
    private var closed = false
    private var started = false
    private var messagesPassed = false
    private val bridge = BrowserProbeBridge(token, { stage, data -> main.post { if (!closed) report.page(stage, data) } })

    fun start() {
        if (started || closed) return
        started = true; status("正在准备文档生命周期与并发验证…")
        io.execute {
            val result = runCatching { BrowserProbeServer(token, { path, key, port ->
                if (path in NativeTwinScripts.PATHS) NativeTwinScripts.html(path, key, port) else LifecyclePages.html(path, key, port)
            }, LifecyclePolicy.PATHS + NativeTwinScripts.PATHS, 128) }
            main.post { if (closed) result.getOrNull()?.close() else result.fold(::open, ::fail) }
        }
    }

    private fun open(local: BrowserProbeServer) {
        server = local
        try {
            val target = BrowserProbeTargets(activity).also { uc = it }
            report.log("CORE", target.versions()); report.log("BRIDGE", target.bindBridge(bridge))
            val state = LifecycleLedger(LifecyclePolicy(token, local.port)).also { ledger = it }
            try {
                nativeProbe = BrowserProbeBridgeHook.observeLifecycle(target.diagnosticOwnership(), bridge) { url ->
                    LifecyclePolicy.PATHS.singleOrNull { state.policy.url(it) == url }
                        ?: NativeTwinScripts.PATHS.singleOrNull { NativeTwinScripts.url(token, local.port, it) == url }
                }
            } catch (error: Throwable) {
                report.log("NATIVE_UNAVAILABLE", "reason=${(error.cause ?: error).javaClass.simpleName} fallback=fixture_only")
            }
            try {
                val routes = BrowserProbeBridgeHook.routeProbe(target, main, routeCapability, token) { url ->
                    NativeTwinScripts.PATHS.singleOrNull { NativeTwinScripts.url(token, local.port, it) == url }
                }.also { routeProbe = it }
                routes.install()
                nativeProbe?.observeFrames(routes::frame)
            } catch (error: Throwable) {
                routeProbe?.close(); routeProbe = null
                report.log("ROUTE_UNAVAILABLE", "reason=${(error.cause ?: error).javaClass.simpleName} binding=unproven")
            }
            val registration = MessageProbeRegistration(activity, token).also { this.registration = it }
            twins = NativeTwinProbe(token, local.port, main, target, registration, nativeProbe, routeProbe, routeCapability, ::finish)
            val runner = LifecycleFlow(state, target, main, report, { passed ->
                messagesPassed = passed
                report.log("MESSAGE_REGRESSION", "pass=$passed next=same_url_route_probe")
                checkNotNull(twins).start()
            }) { nativeProbe?.boundary(it) }
            detachConsole = BrowserProbeBridgeHook.observeConsole(target.webView) { message ->
                val raw = message.message()
                val routeUnavailable = raw?.startsWith(NativeRouteScripts.unavailablePrefix(token)) == true
                val twin = raw?.startsWith(NativeTwinScripts.prefix(token)) == true
                if (closed || raw == null || !routeUnavailable && !twin && !raw.startsWith(LifecycleScripts.prefix(token))) false
                else {
                    main.post {
                        if (!closed) {
                            if (++messages > 256 || raw.length > 2048) { report.error("message_budget"); finish(false) }
                            else try {
                                if (routeUnavailable) routeProbe?.unavailable()
                                else if (twin) twins?.message(JSONObject(raw.removePrefix(NativeTwinScripts.prefix(token))))
                                else runner.message(JSONObject(raw.removePrefix(LifecycleScripts.prefix(token))))
                            }
                            catch (error: Throwable) { fail(error) }
                        }
                    }; true
                }
            }
            registration.apply(LifecycleScripts.isolated(state.policy), LifecyclePolicy.PATHS.map(state.policy::url))
            container.addView(target.view, LinearLayout.LayoutParams(-1, -1))
            main.postDelayed({ if (!closed) { report.error("session_timeout"); finish(false) } }, 60000)
            main.postDelayed({ if (!closed) try { runner.start() } catch (error: Throwable) { fail(error) } }, 500)
            status("正在复查消息、同网址双iframe并发导航及异步销毁。请等待约 25 秒。")
        } catch (error: Throwable) { fail(error) }
    }

    private fun finish(pass: Boolean) {
        if (closed) return
        val complete = pass && messagesPassed
        report.log("SESSION_RESULT", "messagesPassed=$messagesPassed twinFixturePassed=$pass combined=$complete routeBinding=unproven")
        routeProbe?.summary()
        report.log("HTTP", checkNotNull(server).statistics())
        status("测试结束，正在等待内核异步销毁观察完成…")
        close { status("消息及双frame测试${if (complete) "完成" else "未全部通过"}；原生绑定与销毁需读取日志判断，请导出日志。\n${report.text()}") }
    }
    private fun fail(error: Throwable) {
        report.error("failure_${(error.cause ?: error).javaClass.simpleName}")
        close { status("生命周期验证未完成，请导出日志。\n${report.text()}") }
    }
    fun close(complete: (() -> Unit)? = null) {
        if (closed) return
        closed = true; main.removeCallbacksAndMessages(null)
        var removed = true; var detached = true
        try { registration?.close() } catch (_: Throwable) { removed = false }
        try { detachConsole?.invoke() } catch (_: Throwable) { detached = false }
        val pendingBefore = ledger?.pending ?: 0
        routeProbe?.close(); routeProbe = null
        nativeProbe?.observeFrames(null)
        bridge.close()
        val target = uc; val observer = nativeProbe
        target?.let { container.removeView(it.view) }
        server?.close(); io.shutdownNow()
        ledger?.clear(); ledger = null; uc = null; registration = null; detachConsole = null; server = null; twins = null; nativeProbe = null
        NativeDisposeWindow.close(target, observer) {
            report.log("CLOSED", "removeRequested=$removed consoleDetached=$detached documents=0 requests=0 pending=0 pendingDiscarded=$pendingBefore nativeFrameIdentity=false")
            complete?.invoke()
        }
    }
}
