package com.purequark.app.debug.browser.messaging.readback

import android.util.Log
import com.purequark.app.debug.ModuleLog
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener

/** Report independent capabilities. A self-generated document nonce never grants frame authority. */
internal class IsolateReadReport {
    private val snapshots = mutableMapOf<String, List<JSONObject>>()
    private val documentOrdinals = mutableMapOf<String, Int>()
    private var topReader = true
    private var callbackErrors = 0

    fun read(stage: String, raw: String?): JSONObject {
        require(raw != null && raw.length <= 16384) { "Missing or oversized evaluation result" }
        val decoded = JSONTokener(raw).nextValue()
        val data = decoded as? JSONObject ?: JSONObject(decoded as? String ?: error("Invalid evaluation result"))
        val array = data.getJSONArray("rows")
        require(array.length() in 1..9)
        val rows = (0 until array.length()).map { array.getJSONObject(it) }
        topReader = topReader && data.optBoolean("readerTop")
        snapshots[stage] = rows
        log("CALLBACK", "stage=$stage readerTop=${data.optBoolean("readerTop")} frameCount=${data.optInt("frameCount")} rows=${rows.size}")
        for (row in rows) {
            val doc = row.optString("doc")
            val ordinal = if (Regex("[a-f0-9]{32}").matches(doc)) documentOrdinals.getOrPut(doc) { documentOrdinals.size + 1 } else 0
            val events = row.optJSONArray("events") ?: JSONArray()
            log("ROW", "stage=$stage slot=${row.optString("label")} state=${row.optString("status")} " +
                    "document=$ordinal role=${row.optString("role", "none")} events=${events.length()} " +
                    "visible=${row.optBoolean("visible")} marker=${row.optBoolean("marker")} senderBinding=unproven")
        }
        return data
    }

    fun expected(stage: String): Map<String, String> = snapshots[stage].orEmpty()
        .filter { it.optString("status") == "ok" && Regex("[a-f0-9]{32}").matches(it.optString("doc")) }
        .associate { it.getString("label") to it.getString("doc") }

    fun error(stage: String, error: Throwable) {
        callbackErrors++
        log("ERROR", "stage=$stage type=${(error.cause ?: error).javaClass.simpleName.replace(Regex("[^A-Za-z0-9_]"), "_").take(64)}")
    }

    fun summary(): String {
        fun row(stage: String, label: String): JSONObject? = snapshots[stage]?.singleOrNull { it.optString("label") == label }
        fun okay(stage: String, label: String): Boolean = row(stage, label)?.optString("status") == "ok"
        fun count(stage: String, label: String): Int = row(stage, label)?.optJSONArray("events")?.length() ?: -1
        val initial = expected("initial_peek")
        val drained = initial.isNotEmpty() && initial.keys.all {
            count("initial_peek", it) == 2 && count("initial_drain", it) == 2 && count("initial_empty", it) == 0 &&
                    row("initial_drain", it)?.optString("doc") == initial[it]
        }
        val denied = initial.isNotEmpty() && initial.keys.all { row("wrong_key", it)?.optString("status") == "denied" }
        val main = snapshots["initial_main"].orEmpty()
        val isolated = main.isNotEmpty() && main.any { it.optString("label") == "top" && it.optString("status") == "read" } &&
                main.filter { it.optString("status") == "read" }.all { !it.optBoolean("visible") }
        val same = listOf("child0", "child1").all { okay("initial_peek", it) }
        val twins = same && initial["child0"] != initial["child1"] && listOf("child0", "child1").all {
            row("twins_stale", it)?.optString("status") == "stale" && okay("twins_drain", it) &&
                    row("twins_drain", it)?.optString("doc") != initial[it] && count("twins_drain", it) == 2
        }
        val topReload = row("top_stale", "top")?.optString("status") == "stale" && okay("top_drain", "top") &&
                row("top_drain", "top")?.optString("doc") != initial["top"] && count("top_drain", "top") == 2
        val removed = snapshots["removed_isolate"].orEmpty().let { rows -> rows.isNotEmpty() && rows.all {
            it.optString("status") in setOf("missing", "blocked")
        } && rows.any { it.optString("label") == "top" && it.optString("status") == "missing" } }
        val facts = "topQueue=${okay("initial_peek", "top")} drainOnce=$drained wrongKeyDenied=$denied mainHidden=$isolated " +
                "sameOriginReadable=$same crossOriginReadable=${okay("initial_peek", "child2")} " +
                "dynamicReadable=${okay("initial_peek", "child3")} twinsRenewed=$twins topRenewed=$topReload " +
                "removed=$removed readerWasTop=$topReader callbackErrors=$callbackErrors " +
                "nativeFrameDocumentBinding=false automaticInvalidation=false tampermonkey=not_tested"
        log("RESULT", facts)
        return facts
    }

    fun log(stage: String, facts: String) {
        val line = "BROWSER_ISOLATE_READ_$stage revision=1 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
    }
}
