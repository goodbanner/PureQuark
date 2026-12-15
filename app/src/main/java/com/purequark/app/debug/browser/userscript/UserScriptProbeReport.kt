package com.purequark.app.debug.browser.userscript

import android.util.Log
import com.purequark.app.debug.ModuleLog
import org.json.JSONObject
import org.json.JSONTokener

/** These are controlled fixture results, not trusted sender identity for an extension runtime. */
internal class UserScriptProbeReport {
    private val lines = ArrayDeque<String>()
    private val first = mutableMapOf<String, JSONObject>()
    private val sampled = mutableMapOf<String, JSONObject>()
    private var isolateValue = "missing"
    val ready = mutableSetOf<String>()

    fun log(stage: String, facts: String) {
        val line = "BROWSER_USERSCRIPT_$stage revision=2 $facts"
        Log.i("PureQuark", line)
        ModuleLog.write(Log.INFO, line)
        if (lines.size >= 160) lines.removeFirst()
        lines.addLast(line.removePrefix("BROWSER_USERSCRIPT_"))
    }

    fun begin(case: UserScriptProbeCase) {
        first.clear(); sampled.clear(); ready.clear(); isolateValue = "missing"
        log("CASE", "case=${case.key} timing=${case.timing} allFrames=${case.allFrames} isolated=${case.isolated}")
    }

    fun page(case: UserScriptProbeCase, stage: String, data: JSONObject) {
        val role = data.optString("role")
        if (role !in ROLES || data.optString("caseKey") != case.key) return
        when (stage) {
            "page_first" -> first[role] = data
            "page_ready" -> ready += role
            "all_frame" -> sampled[role] = data
            else -> return
        }
        val gate = data.optString("gate").takeIf { it in setOf("allowed", "denied", "none") } ?: "invalid"
        log("PAGE", "case=${case.key} stage=$stage role=$role trace=${trace(data)} nativeTrace=${trace(data, "nativeTrace")} gate=$gate " +
            "global=${global(data)} ready=${state(data, "ready")} " +
            "injectionState=${state(data, "injectionState")} body=${body(data)}")
    }

    fun isolate(case: UserScriptProbeCase, raw: String?) {
        val value = try {
            val decoded = raw?.let { JSONTokener(it).nextValue() }
            val data = if (decoded is String) JSONObject(decoded) else decoded as? JSONObject
            data?.let(::globalValue) ?: "unknown"
        } catch (_: Exception) { "unparsed" }
        isolateValue = value
        log("ISOLATE", "case=${case.key} value=$value")
    }

    fun summary(case: UserScriptProbeCase) {
        val expectedTrace = "${case.key},"
        val expectedGlobal = if (case.isolated) "none" else case.key
        val failures = ROLES.filter { role ->
            val sample = sampled[role]
            sample == null || trace(sample) != (if (role in case.expected) expectedTrace else "none") ||
                global(sample) != (if (role in case.expected) expectedGlobal else "none")
        }
        val early = first.filterValues { trace(it) == expectedTrace }.keys
        val isolateExpected = if (case.isolated && "top" in case.expected) case.key else "none"
        val isolatePassed = isolateValue == isolateExpected
        val nativeUnexpected = sampled.filter { (role, data) -> role !in case.expected && trace(data, "nativeTrace") != "none" }.keys
        val nativeMissing = case.expected.filter { role -> sampled[role]?.let { trace(it, "nativeTrace") } != expectedTrace }
        log("CASE_RESULT", "case=${case.key} scopeGuardPassed=${failures.isEmpty() && isolatePassed} " +
            "nativeUnexpected=${roles(nativeUnexpected)} nativeMissing=${roles(nativeMissing)} " +
            "isolatePassed=$isolatePassed failed=${roles(failures)} firstSeen=${roles(early)} " +
            "missing=${roles(ROLES - sampled.keys)}")
    }

    fun text(): String = lines.joinToString("\n")
    private fun roles(values: Collection<String>) = values.sorted().joinToString(",").ifEmpty { "none" }
    private fun trace(data: JSONObject, key: String = "trace"): String = data.optString(key).takeIf {
        it == "none" || it.length <= 160 && it.split(',').all { tag -> tag.isEmpty() || tag in TAGS }
    } ?: "invalid"
    private fun global(data: JSONObject) = data.optString("global").takeIf { it == "none" || it in TAGS } ?: "invalid"
    private fun globalValue(data: JSONObject) = data.optString("value").takeIf { it == "none" || it in TAGS } ?: "invalid"
    private fun state(data: JSONObject, key: String) = data.optString(key).takeIf {
        it in setOf("loading", "interactive", "complete", "none")
    } ?: "unknown"
    private fun body(data: JSONObject) = data.optString("injectionBody").takeIf {
        it in setOf("true", "false", "none")
    } ?: "unknown"

    companion object {
        val ROLES = setOf("top", "same", "cross", "dynamic", "outside")
        private val TAGS = UserScriptProbeCase.entries.map { it.key }.toSet()
    }
}
