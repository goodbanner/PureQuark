package com.purequark.app.debug.browser.messaging.relay

import android.util.Log
import com.purequark.app.debug.ModuleLog
import org.json.JSONObject
import org.json.JSONTokener

/** Independent transport checks; source is a DOM WindowProxy, not a native RenderFrameHost. */
internal class CrossRelayReport {
    private val snapshots = mutableMapOf<String, JSONObject>()
    private val ordinals = mutableMapOf<String, Int>()
    private var errors = 0
    private var mainHidden = false
    private var reordered = false
    private val navigations = mutableMapOf<String, JSONObject>()

    fun decode(raw: String?): JSONObject {
        require(raw != null && raw.length <= 16384)
        val value = JSONTokener(raw).nextValue()
        return value as? JSONObject ?: JSONObject(value as? String ?: error("Invalid callback"))
    }

    fun ordinary(raw: String?) { mainHidden = decode(raw).optBoolean("hidden"); log("MAIN", "hidden=$mainHidden") }

    fun reorder(preserved: Boolean) { reordered = preserved; log("REORDER", "statePreservingMove=$preserved") }

    fun navigation(phase: String, raw: String?) {
        val data = decode(raw)
        navigations[phase] = data
        log("CHILD_NAVIGATION", "phase=$phase loads=${data.optInt("loads")} srcUnchanged=${data.optBoolean("srcUnchanged")} " +
                "windowStable=${data.optBoolean("windowStable")} connected=${data.optBoolean("connected")} frames=${data.optInt("frames")}")
    }

    fun capture(stage: String, data: JSONObject) {
        snapshots[stage] = JSONObject(data.toString())
        val rows = data.optJSONArray("rows")
        log("SAMPLE", "stage=$stage frames=${data.optInt("frames", -1)} live=${data.optInt("live", -1)} " +
                "accepted=${data.optInt("accepted")} duplicate=${data.optInt("duplicates")} cryptoRejected=${data.optInt("cryptoRejected")} " +
                "sourceRejected=${data.optInt("sourceRejected")} staleRejected=${data.optInt("staleRejected")} " +
                "removedRejected=${data.optInt("removedRejected")} held=${data.optInt("held")} cancelled=${data.optInt("cancelled")} " +
                "navigationNotices=${data.optInt("navigationNotices")} errors=${data.optInt("errors")}")
        if (rows != null) for (index in 0 until rows.length()) {
            val row = rows.getJSONObject(index)
            val doc = row.optString("doc")
            val id = if (doc.matches(Regex("[a-f0-9]{32}"))) ordinals.getOrPut(doc) { ordinals.size + 1 } else 0
            log("DOCUMENT", "stage=$stage record=${row.optInt("ordinal")} document=$id live=${row.optBoolean("live")} " +
                    "reason=${row.optString("reason")} notice=${row.optString("notice", "none")} originKind=${row.optString("originKind", "unknown")} " +
                    "acks=${row.optInt("acks")} pending=${row.optInt("pending")} " +
                    "connected=${row.optBoolean("connected")} nativeBinding=false")
        }
    }

    fun error(stage: String, failure: Throwable) {
        errors++
        log("ERROR", "stage=$stage type=${(failure.cause ?: failure).javaClass.simpleName.replace(Regex("[^A-Za-z0-9_]"), "_").take(64)}")
    }

    fun summary(): String {
        fun data(stage: String) = snapshots[stage] ?: JSONObject()
        fun docs(stage: String): Set<String> {
            val rows = data(stage).optJSONArray("rows") ?: return emptySet()
            return (0 until rows.length()).asSequence().map { rows.getJSONObject(it) }.filter { it.optBoolean("live") }
                .map { it.optString("doc") }.filter { it.matches(Regex("[a-f0-9]{32}")) }.toSet()
        }
        val initial = docs("initial")
        val reloaded = docs("reloaded")
        val negative = data("negative")
        val stale = data("stale_release")
        val removed = data("removed_release")
        val roundTrip = initial.size == 2 && data("initial").optInt("accepted") == 2
        val renewed = reloaded.size == 2 && reloaded.intersect(initial).isEmpty() && data("reloaded").optInt("accepted") == 4
        fun autonomous(phase: String, before: String, acceptedBefore: Int, rejected: Int): Boolean {
            val navigation = navigations[phase] ?: return false
            val old = docs(before)
            val fresh = docs("fresh_$phase")
            val staleData = data("stale_$phase")
            val rows = staleData.optJSONArray("rows") ?: return false
            val retired = (0 until rows.length()).asSequence().map { rows.getJSONObject(it) }
                .filter { it.optString("doc") in old }.toList()
            val freshRows = data("fresh_$phase").optJSONArray("rows") ?: return false
            val origin = if (phase == "self_cross") "alternate" else "cross"
            val originMatched = (0 until freshRows.length()).asSequence().map { freshRows.getJSONObject(it) }
                .filter { it.optBoolean("live") }.all { it.optString("originKind") == origin }
            return navigation.optString("phase") == phase && navigation.optInt("loads") == 2 &&
                    navigation.optBoolean("srcUnchanged") && navigation.optBoolean("windowStable") && navigation.optBoolean("connected") &&
                    navigation.optInt("frames") == 2 && old.size == 2 && fresh.size == 2 && old.intersect(fresh).isEmpty() &&
                    staleData.optInt("staleRejected") >= rejected && staleData.optInt("accepted") == acceptedBefore &&
                    retired.size == 2 && retired.all { !it.optBoolean("live") && it.optString("reason") == "load" &&
                        it.optString("notice") == phase && it.optInt("pending", -1) == 0 } && originMatched &&
                    data("fresh_$phase").optInt("accepted") == acceptedBefore + 2
        }
        val facts = "crossRoundTrip=$roundTrip mainHidden=$mainHidden " +
                "replayRejected=${negative.optInt("duplicates") >= 2} tamperRejected=${negative.optInt("cryptoRejected") >= 2} " +
                "wrongSourceRejected=${negative.optInt("sourceRejected") >= 1} " +
                "reorderedStable=${reordered && initial.size == 2 && docs("reordered") == initial} reloadedFresh=$renewed " +
                "lateReloadRejected=${stale.optInt("staleRejected") >= 2 && stale.optInt("accepted") == 2} " +
                "selfReloadPassed=${autonomous("self_reload", "reloaded", acceptedBefore = 4, rejected = 4)} " +
                "selfCrossPassed=${autonomous("self_cross", "fresh_self_reload", acceptedBefore = 6, rejected = 6)} " +
                "lateRemovedRejected=${removed.optInt("removedRejected") >= 2 && removed.optInt("accepted") == 8 && removed.optInt("live", -1) == 0} " +
                "pendingCancelled=${stale.optInt("cancelled") >= 2 && removed.optInt("cancelled") >= 8} " +
                "callbackErrors=$errors scriptErrors=${data("removed_release").optInt("errors")} " +
                "nativeFrameDocumentBinding=false navigationStartInvalidation=false productionInvalidation=false tampermonkey=not_tested"
        log("RESULT", facts)
        return facts
    }

    fun log(stage: String, facts: String) {
        val line = "BROWSER_CROSS_RELAY_$stage revision=2 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
    }
}
