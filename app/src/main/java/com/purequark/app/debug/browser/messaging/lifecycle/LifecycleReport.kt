package com.purequark.app.debug.browser.messaging.lifecycle

import android.util.Log
import com.purequark.app.debug.ModuleLog
import org.json.JSONObject

/** Fixed diagnostic fields only; URLs, session IDs, credentials and ciphertext stay out of logs. */
internal class LifecycleReport {
    private val lines = ArrayDeque<String>()
    private val ready = mutableMapOf<String, Int>()
    private val leaks = mutableSetOf<String>()
    var errors = 0
        private set
    fun log(stage: String, facts: String) {
        val line = "BROWSER_LIFECYCLE_$stage revision=1 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
        if (lines.size >= 240) lines.removeFirst()
        lines.addLast(line.removePrefix("BROWSER_LIFECYCLE_"))
    }
    fun page(stage: String, data: JSONObject) {
        val path = data.optString("path"); if (path !in LifecyclePolicy.PATHS) return
        if (stage == "page_ready") ready[path] = (ready[path] ?: 0) + 1
        if (data.optBoolean("credentialSeen") || data.optBoolean("plaintextSeen")) leaks += path
        log("PAGE", "stage=$stage path=$path packets=${data.optInt("packets")} credentialSeen=${data.optBoolean("credentialSeen")} plaintextSeen=${data.optBoolean("plaintextSeen")}")
    }
    fun error(reason: String) { errors++; log("ERROR", "reason=$reason") }
    fun summary(ledger: LifecycleLedger): Boolean {
        val pageMissing = EXPECTED.filter { (path, count) -> (ready[path] ?: 0) < count }.keys.joinToString(",").ifEmpty { "none" }
        val rows = ledger.requests.values
        val incomplete = rows.count { it.state == "pending" || it.state == "invalidated" && !it.staleRejected }
        val pass = errors == 0 && ledger.rejected == 0 && leaks.isEmpty() && pageMissing == "none" &&
            rows.size == 48 && rows.count { it.settled != null } == 40 && rows.count { it.ignored } == 24 &&
            rows.count { it.staleRejected } == 4 && incomplete == 4 && ledger.pending == 4 && ledger.missing() == "none"
        log("RESULT", "pass=$pass ${ledger.summary()} pageMissing=$pageMissing leaks=${leaks.sorted().joinToString(",").ifEmpty { "none" }} " +
            "errors=$errors nativeFrameIdentity=false nativeFrameTargeted=false navigationInvalidation=fixture_coordinator tampermonkey=not_tested")
        return pass
    }
    fun text(): String = lines.joinToString("\n")
    private companion object { val EXPECTED = mapOf("top" to 1, "same" to 2, "same_next" to 1, "cross" to 1, "cross_next" to 1, "dynamic" to 2) }
}
