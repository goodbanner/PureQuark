package com.purequark.app.debug.browser.messaging.relay

import android.os.Handler
import android.os.SystemClock
import com.purequark.app.debug.browser.BrowserProbeTargets
import org.json.JSONObject

/** Bounded serial phases; held acknowledgements exercise checks after asynchronous completion. */
internal class CrossRelayFlow(
    private val target: BrowserProbeTargets, private val main: Handler,
    private val token: String, private val port: Int, private val key: String,
    private val report: CrossRelayReport, private val finish: () -> Unit,
) {
    private var closed = false
    private var navigation = 0
    private var expectedPhase = ""
    private var ready: (() -> Unit)? = null
    private val autonomous = CrossRelayNavigationFlow(::command, { stage, accepts, next -> sample(stage, accepts, next = next) },
        { phase, next -> change(phase) {
            evaluate("inspect_$phase", "main", CrossRelayNavigation.inspect()) { raw -> report.navigation(phase, raw); next() }
        } }, ::holdForRemove)

    fun start() = change("initial") { command("begin") { sample("initial", { it.optInt("accepted") == 2 }) {
        evaluate("ordinary", "main", CrossRelayPages.ordinary(token)) { raw ->
            report.ordinary(raw)
            command("negative") { sample("negative", { it.optInt("duplicates") >= 2 && it.optInt("cryptoRejected") >= 2 && it.optInt("sourceRejected") >= 1 }) {
                change("reorder") { sample("reordered", { it.optInt("live") == 2 }) { holdForReload() } }
            } }
        }
    } } }

    fun page(stage: String, data: JSONObject) {
        if (closed || stage != "page_ready" || data.optString("phase") != expectedPhase) return
        val next = ready ?: return
        ready = null
        if (expectedPhase == "reorder") report.reorder(data.optBoolean("preserved"))
        main.postDelayed({ if (!closed) safe(next) }, 200)
    }

    private fun holdForReload() = command("hold") { sample("held_reload", { it.optInt("held") == 2 }) {
        change("reload") {
            command("release") { sample("stale_release", { it.optInt("staleRejected") >= 2 }) {
                command("begin") { sample("reloaded", { it.optInt("accepted") == 4 }) { autonomous.start() } }
            } }
        }
    } }

    private fun holdForRemove() = command("hold") { sample("held_remove", { it.optInt("held") == 2 }) {
        change("remove") { command("release") {
            sample("removed_release", { it.optInt("removedRejected") >= 2 && it.optInt("live", -1) == 0 && it.optInt("accepted") == 8 }) { finish() }
        } }
    } }

    private fun command(action: String, next: () -> Unit) =
        evaluate("command_$action", "isolate", CrossRelayScripts.call(token, key, action)) { next() }

    private fun change(phase: String, next: () -> Unit) {
        if (closed) return
        val current = ++navigation
        expectedPhase = phase; ready = next
        report.log("NAVIGATION", "phase=$phase epoch=$current")
        main.postDelayed({ if (!closed && navigation == current && ready != null) {
            ready = null; report.error("ready_$phase", IllegalStateException("Readiness timeout")); finish()
        } }, 6500)
        when (phase) {
            "initial" -> safe { target.load(CrossRelayCrypto.url(token, port, top = true)) }
            in CrossRelayNavigation.PHASES -> {
                evaluate("watch_$phase", "main", CrossRelayNavigation.watch(phase)) { command("navigate_$phase") {} }
            }
            else -> evaluate("navigate_$phase", "main", CrossRelayPages.change(phase)) {}
        }
    }

    private fun sample(stage: String, accepts: (JSONObject) -> Boolean, attempt: Int = 0, next: () -> Unit) {
        evaluate("read_$stage", "isolate", CrossRelayScripts.read(token, key)) { raw ->
            val data = report.decode(raw)
            if (accepts(data) || attempt >= 12) {
                report.capture(stage, data)
                if (!accepts(data)) { report.error("sample_$stage", IllegalStateException("Expectation timeout")); finish() }
                else next()
            } else main.postDelayed({ if (!closed) sample(stage, accepts, attempt + 1, next) }, 150)
        }
    }

    private fun evaluate(stage: String, mode: String, script: String, next: (String?) -> Unit) {
        if (closed) return
        val begin = SystemClock.elapsedRealtime()
        var completed = false
        fun complete(raw: String?, failure: Throwable?) {
            if (closed || completed) return
            completed = true
            report.log("CALLBACK", "stage=$stage mode=$mode elapsedMs=${SystemClock.elapsedRealtime() - begin} success=${failure == null}")
            if (failure != null) { report.error(stage, failure); finish() } else safe { next(raw) }
        }
        main.postDelayed({ complete(null, IllegalStateException("Callback timeout")) }, 2000)
        try {
            target.evaluate(mode, script) { raw -> main.post { complete(raw, null) } }
            report.log("INVOKE", "stage=$stage mainCallMs=${SystemClock.elapsedRealtime() - begin}")
        } catch (error: Throwable) { complete(null, error) }
    }

    private fun safe(next: () -> Unit) { try { next() } catch (error: Throwable) { report.error("flow", error); finish() } }
    fun close() { closed = true; ready = null }
}
