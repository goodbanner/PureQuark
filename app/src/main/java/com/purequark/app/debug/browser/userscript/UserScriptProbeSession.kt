package com.purequark.app.debug.browser.userscript

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.widget.LinearLayout
import com.purequark.app.debug.browser.BrowserProbeBridge
import com.purequark.app.debug.browser.BrowserProbeServer
import com.purequark.app.debug.browser.BrowserProbeTargets
import java.util.UUID
import java.util.concurrent.Executors

/** Manual registration with exact loopback URLs; every exit attempts ID-scoped removal. */
internal class UserScriptProbeSession(
    private val activity: Activity,
    private val container: LinearLayout,
    private val status: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "PureQuark-UserScriptSetup") }
    private val token = UUID.randomUUID().toString().replace("-", "")
    private val report = UserScriptProbeReport()
    @Volatile private var case = UserScriptProbeCase.MAIN_TOP
    private var closed = false
    private var started = false
    private var index = -1
    private var sampled = false
    private var advancing = false
    private var server: BrowserProbeServer? = null
    private var uc: BrowserProbeTargets? = null
    private var scripts: UserScriptProbeTargets? = null
    private val bridge = BrowserProbeBridge(token, { stage, data ->
        main.post {
            if (!closed) {
                report.page(case, stage, data)
                if (!sampled && report.ready.containsAll(UserScriptProbeReport.ROLES)) {
                    sampled = true
                    val expected = index
                    val delay = if (case == UserScriptProbeCase.TIMING_T1) 2500L else 500L
                    main.postDelayed({ if (!closed && index == expected) sample(expected) }, delay)
                }
            }
        }
    }, 128)

    fun start() {
        if (started || closed) return
        started = true
        status("正在准备限定本机页面的用户脚本注册验证…")
        io.execute {
            val result = runCatching { BrowserProbeServer(token, { role, key, port ->
                UserScriptProbePages.html(role, key, port, case)
            }, UserScriptProbeReport.ROLES, 128) }
            main.post { if (closed) result.getOrNull()?.close() else result.fold(::open, ::fail) }
        }
    }

    private fun open(local: BrowserProbeServer) {
        server = local
        try {
            val target = BrowserProbeTargets(activity)
            uc = target
            report.log("CORE", target.versions())
            report.log("BRIDGE_SETUP", target.bindBridge(bridge))
            scripts = UserScriptProbeTargets(activity, token, local.port)
            container.addView(target.view, LinearLayout.LayoutParams(-1, -1))
            main.postDelayed({ if (!closed) close() }, 90000)
            next()
        } catch (error: Throwable) { fail(error) }
    }

    private fun next() {
        if (closed) return
        index++
        if (index >= UserScriptProbeCase.entries.size) {
            report.log("FINISHED", "cases=$index tampermonkey=not_tested")
            release()
            status("注册验证已结束，资源已释放。\n${report.text()}")
            return
        }
        case = UserScriptProbeCase.entries[index]
        sampled = false; advancing = false
        report.begin(case)
        try { scripts?.apply(case) } catch (error: Throwable) { fail(error); return }
        val expected = index
        main.postDelayed({
            if (!closed && index == expected) {
                uc?.load(checkNotNull(server).url)
                main.postDelayed({ if (!closed && index == expected && !advancing) sample(expected) }, 6500)
            }
        }, 500)
        status("正在验证第 ${index + 1}/${UserScriptProbeCase.entries.size} 项：${case.key}\n${report.text()}")
    }

    private fun sample(expected: Int) {
        if (closed || advancing || index != expected) return
        advancing = true
        try {
            report.log("HTTP", "case=${case.key} ${checkNotNull(server).statistics()}")
            uc?.evaluate("all", UserScriptProbePages.inspect()) { /* Read the controlled per-frame bridge reports. */ }
            uc?.evaluate("isolate", UserScriptProbePages.isolate()) { raw ->
                main.post { if (!closed && index == expected) report.isolate(case, raw) }
            }
            main.postDelayed({ if (!closed && index == expected) { report.summary(case); next() } }, 1200)
        } catch (error: Throwable) { fail(error) }
    }

    private fun fail(error: Throwable) {
        report.log("FAILED", "type=${(error.cause ?: error).javaClass.simpleName}")
        release()
        status("验证未完成，请导出日志。\n${report.text()}")
    }

    fun close() { release() }
    private fun release() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        var removed = true
        try { scripts?.close() } catch (_: Throwable) { removed = false }
        bridge.close()
        uc?.let { container.removeView(it.view); it.close() }
        server?.close()
        server?.let { report.log("HTTP_CLOSED", it.statistics()) }
        io.shutdownNow()
        report.log("CLOSED", "removeRequested=$removed webviewReleased=true serverClosed=true")
        if (!removed) report.log("CLEANUP_FAILED", "action=restart_quark_required")
    }
}
