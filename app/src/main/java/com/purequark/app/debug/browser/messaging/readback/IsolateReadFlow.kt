package com.purequark.app.debug.browser.messaging.readback

import android.os.Handler
import android.os.SystemClock
import com.purequark.app.debug.browser.BrowserProbeTargets
import org.json.JSONObject

/** Finite callback sequence: no permanent polling and no assignment of native frame identities. */
internal class IsolateReadFlow(
    private val target: BrowserProbeTargets, private val main: Handler,
    private val token: String, private val port: Int, private val key: String,
    private val report: IsolateReadReport, private val remove: () -> Unit,
    private val finish: () -> Unit,
) {
    private var closed = false
    private var epoch = 0
    private var readiness: (() -> Unit)? = null
    private var expectReload = false

    fun start() = navigate(twins = false, removed = false) { initial(0) }

    fun page(stage: String, data: JSONObject) {
        if (closed) return
        if (stage == "page_first") report.log("PAGE_FIRST", "role=${data.optString("role")} earlyMarker=${data.optBoolean("marker")}")
        if (stage != "page_ready" || data.optString("role") != "top" || data.optInt("children") != 4 ||
            data.optBoolean("reloaded") != expectReload) return
        val next = readiness ?: return
        readiness = null
        main.postDelayed({ if (!closed) advance(next) }, 250)
    }

    private fun initial(index: Int) {
        val stages = listOf("initial_main", "initial_peek", "wrong_key", "initial_drain", "initial_empty")
        if (index == stages.size) {
            navigate(twins = true, removed = false) { twins(0) }; return
        }
        val stage = stages[index]
        val script = if (index == 0) IsolateReadScripts.mainControl(token)
        else IsolateReadScripts.collect(token, if (index == 2) "invalid_$key" else key,
            if (index >= 3) "drain" else "peek")
        evaluate(stage, if (index == 0) "main" else "isolate", script) { initial(index + 1) }
    }

    private fun twins(index: Int) {
        val stages = listOf("twins_stale", "twins_drain", "twins_empty")
        if (index == stages.size) {
            navigate(twins = false, removed = false) { top(0) }; return
        }
        evaluate(stages[index], "isolate", IsolateReadScripts.collect(token, key, "drain",
            if (index == 0) report.expected("initial_peek") else emptyMap())) { twins(index + 1) }
    }

    private fun top(index: Int) {
        val stages = listOf("top_stale", "top_drain", "top_empty")
        if (index == stages.size) {
            remove()
            report.log("UNREGISTERED", "requestReturned=true freshNavigationNext=true")
            main.postDelayed({ if (!closed) navigate(twins = false, removed = true) {
                evaluate("removed_isolate", "isolate", IsolateReadScripts.collect(token, key, "peek")) { finish() }
            } }, 500)
            return
        }
        evaluate(stages[index], "isolate", IsolateReadScripts.collect(token, key, "drain",
            if (index == 0) report.expected("initial_peek") else emptyMap())) { top(index + 1) }
    }

    private fun navigate(twins: Boolean, removed: Boolean, next: () -> Unit) {
        if (closed) return
        val current = ++epoch
        expectReload = twins; readiness = next
        report.log("NAVIGATION", "epoch=$current scope=${if (twins) "twins" else "top"} registered=${!removed}")
        main.postDelayed({
            if (!closed && epoch == current && readiness != null) {
                readiness = null; report.error("ready_timeout", IllegalStateException("Fixture readiness timeout")); finish()
            }
        }, 6500)
        if (twins) evaluate("reload_twins", "main", "globalThis.__pqReadReloadTwins();'requested'", inspect = false) {}
        else advance { target.load(IsolateReadScripts.url(token, port, "top")) }
    }

    private fun evaluate(stage: String, mode: String, script: String, inspect: Boolean = true, next: () -> Unit) {
        if (closed) return
        val current = epoch
        val begin = SystemClock.elapsedRealtime()
        var completed = false
        fun complete(raw: String?, error: Throwable?) {
            if (closed || epoch != current) return
            if (completed) {
                if (error == null) report.log("LATE_CALLBACK", "stage=$stage ignored=true")
                return
            }
            completed = true
            report.log("EVALUATION", "stage=$stage mode=$mode elapsedMs=${SystemClock.elapsedRealtime() - begin} callback=${error == null}")
            if (error != null) report.error(stage, error)
            else if (inspect) try { report.read(stage, raw) } catch (failure: Throwable) { report.error(stage, failure) }
            advance(next)
        }
        main.postDelayed({ complete(null, IllegalStateException("Evaluation timeout")) }, 2000)
        try {
            target.evaluate(mode, script) { raw -> main.post { complete(raw, null) } }
            report.log("INVOKE", "stage=$stage mode=$mode mainCallMs=${SystemClock.elapsedRealtime() - begin}")
        }
        catch (error: Throwable) { complete(null, error) }
    }

    private fun advance(next: () -> Unit) {
        try { next() } catch (error: Throwable) { report.error("flow", error); finish() }
    }

    fun close() { closed = true; readiness = null; epoch++ }
}
