package com.purequark.app.debug.browser

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.widget.LinearLayout
import androidx.core.view.isVisible
import java.util.UUID
import java.util.concurrent.Executors

/** All UC calls run on main; no blocking waits and no hooks on normal browsing. */
internal class BrowserProbeSession(
    private val activity: Activity,
    private val container: LinearLayout,
    private val status: (String) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val io = Executors.newSingleThreadExecutor { task ->
        Thread(task, "PureQuark-ProbeSetup").apply { isDaemon = true }
    }
    private val report = BrowserProbeReport()
    private val token = UUID.randomUUID().toString().replace("-", "")
    private val messages = BrowserProbeBridge(token, { stage, data ->
        main.post {
            if (!closed) {
                report.page(stage, data)
                if (report.ready.containsAll(BrowserProbePages.roles)) evaluate()
            }
        }
    })
    @Volatile private var closed = false
    private var server: BrowserProbeServer? = null
    private var targets: BrowserProbeTargets? = null
    private var started = false
    private var evaluating = false
    private var providerCalls = 0
    private var currentStep = 0
    private var completed = false

    fun start() {
        if (started || closed) return
        started = true
        status("正在创建专用测试页面…")
        report.log("START", "scope=owned_uc_webview registration=not_tested")
        io.execute {
            val result = runCatching { BrowserProbeServer(token) }
            main.post {
                if (closed) result.getOrNull()?.close() else result.fold(::open, ::fail)
            }
        }
    }

    private fun open(local: BrowserProbeServer) {
        server = local
        try {
            val begin = SystemClock.elapsedRealtime()
            val uc = BrowserProbeTargets(activity)
            targets = uc
            report.log("CORE", uc.versions())
            report.log("CAPABILITY", uc.capability())
            report.log("BRIDGE_SETUP", uc.bindBridge(messages))
            uc.bindHead(token) { type, scoped ->
                main.post {
                    if (!closed && providerCalls++ < 12) report.log("PROVIDER", "type=$type scoped=$scoped")
                }
            }
            container.addView(uc.view, LinearLayout.LayoutParams(-1, 0, 1f))
            report.log("CREATED", "durationMs=${SystemClock.elapsedRealtime() - begin} visible=${uc.view.isVisible}")
            status("正在等待顶层页、同源、跨源及动态 iframe…")
            uc.load(local.url)
            main.postDelayed({ if (!closed) evaluate() }, 6000)
            main.postDelayed({ if (!closed) finish() }, 18000)
            main.postDelayed({ if (!closed) close() }, 90000)
        } catch (error: Throwable) { fail(error) }
    }

    private fun evaluate() {
        if (evaluating || closed || targets == null) return
        evaluating = true
        status("正在读取主环境、隔离环境及 iframe 回调…")
        step(0)
    }

    private fun step(index: Int) {
        if (closed) return
        val stages = listOf("main_init", "isolate_init", "isolate_read", "main_read", "all_frame")
        if (index >= stages.size) {
            main.postDelayed({ if (!closed) finish() }, 1000)
            return
        }
        currentStep = index
        val stage = stages[index]
        val mode = if (stage.startsWith("isolate")) "isolate" else if (stage == "all_frame") "all" else "main"
        val script = when (index) {
            0 -> BrowserProbeScripts.mainInitialize(token)
            1 -> BrowserProbeScripts.isolateInitialize()
            2 -> BrowserProbeScripts.isolateRead()
            3 -> BrowserProbeScripts.mainRead()
            else -> BrowserProbeScripts.allFrames(token)
        }
        var done = false
        fun complete(raw: String?, timeout: Boolean) {
            if (done || closed || currentStep != index) return
            done = true
            if (timeout) report.log("TIMEOUT", "stage=$stage") else report.evaluation(stage, raw)
            step(index + 1)
        }
        main.postDelayed({ complete(null, true) }, 2000)
        try {
            targets?.evaluate(mode, script) { raw -> main.post { complete(raw, false) } }
        } catch (error: Throwable) {
            report.log("CALL_FAILED", "stage=$stage type=${cause(error)}")
            complete(null, true)
        }
    }

    fun finish() {
        if (closed) return
        if (!started || !evaluating || currentStep < 4) {
            status("采样尚未完成，请等待自动汇总。\n${report.text()}")
            return
        }
        if (!completed) {
            completed = true
            report.log("SUMMARY", report.summary())
        }
        status("本轮采样结果（缺失项不算通过）\n${report.text()}\n\n关闭窗口会释放测试页面；90 秒后自动清理。")
    }

    private fun fail(error: Throwable) {
        report.log("FAILED", "type=${cause(error)}")
        status("测试未完成：${cause(error)}\n${report.text()}")
        close()
    }

    fun close() {
        if (closed) return
        closed = true
        main.removeCallbacksAndMessages(null)
        messages.close()
        targets?.let { container.removeView(it.view); it.close() }
        targets = null
        server?.close()
        server = null
        io.shutdownNow()
        report.log("CLOSED", "webviewReleased=true serverClosed=true")
    }

    private fun cause(error: Throwable): String = (error.cause ?: error).javaClass.simpleName
}
