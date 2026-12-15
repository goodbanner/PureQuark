package com.purequark.app.debug.browser

import android.util.Log
import com.purequark.app.debug.ModuleLog
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

/** Whitelist only test facts; never record webpage text, addresses, cookies, or the session token. */
internal class BrowserProbeReport {
    private val lines = ArrayDeque<String>()
    val first = linkedMapOf<String, Boolean>()
    val ready = linkedSetOf<String>()
    val frames = linkedSetOf<String>()
    val bridge = linkedSetOf<String>()
    private val evaluations = linkedMapOf<String, JSONObject>()

    fun log(stage: String, facts: String) {
        val line = "BROWSER_PROBE_$stage revision=2 $facts"
        Log.i("PureQuark", line)
        ModuleLog.write(Log.INFO, line)
        if (lines.size == 50) lines.removeFirst()
        lines.addLast(line.removePrefix("BROWSER_PROBE_"))
    }

    fun page(stage: String, data: JSONObject) {
        val role = data.optString("role")
        if (role !in BrowserProbePages.roles) return
        when (stage) {
            "page_first" -> first[role] = data.optBoolean("headSeen")
            "page_ready" -> ready += role
            "all_frame" -> frames += role
            "bridge_ack" -> if (data.optBoolean("ack")) bridge += role
        }
        val state = data.optString("ready").takeIf { it in setOf("loading", "interactive", "complete") } ?: "unknown"
        log("PAGE", "stage=$stage role=$role ready=$state head=${data.optBoolean("headSeen")} ack=${data.optBoolean("ack")}")
    }

    fun evaluation(stage: String, raw: String?) {
        val data = try {
            val decoded = if (raw == null) null else JSONTokener(raw).nextValue()
            if (decoded is String) JSONObject(decoded) else decoded as? JSONObject
        } catch (_: Exception) { null }
        if (data == null) {
            log("EVAL", "stage=$stage result=unparsed chars=${raw?.length ?: 0}")
            return
        }
        evaluations[stage] = data
        val facts = listOf("test", "prior", "value", "dom", "bridge", "bridgeType", "methodType", "firstState",
            "headSeen", "page", "sharedDom", "crossBlocked", "frames", "role", "ack")
            .mapNotNull { key ->
                if (!data.has(key)) null else data.opt(key)?.toString()
                    ?.takeIf { it.matches(Regex("[A-Za-z0-9_:.-]{1,48}")) }?.let { "$key=$it" }
            }.joinToString(" ")
        log("EVAL", "stage=$stage $facts")
    }

    fun summary(): String {
        val init = evaluations["isolate_init"]
        val read = evaluations["isolate_read"]
        val main = evaluations["main_read"]
        val isolated = if (init == null || main == null) "unknown" else
            (init.optString("prior") == "undefined" && main.optString("value") == "main").toString()
        val persistent = if (read == null) "unknown" else (read.optString("value") == "isolate").toString()
        return "isolated=$isolated persistent=$persistent first=${roles(first.filterValues { it }.keys)} " +
                "firstFailed=${roles(first.filterValues { !it }.keys)} " +
                "firstMissing=${roles(BrowserProbePages.roles - first.keys)} ready=${roles(ready)} " +
                "allFrame=${roles(frames)} bridge=${roles(bridge)} registration=not_tested"
    }

    fun text(): String = summary() + "\n\n" + lines.joinToString("\n")

    private fun roles(values: Set<String>): String = values.sorted().joinToString(",").ifEmpty { "none" }

    companion object {
        fun isFixtureUrl(url: String?, token: String): Boolean = try {
            val uri = URI(url ?: "")
            uri.scheme == "http" && uri.host in setOf("127.0.0.1", "localhost") &&
                    uri.rawUserInfo == null && uri.port > 0 &&
                    uri.path in BrowserProbePages.roles.map { "/$token/$it" } && uri.query == null && uri.fragment == null
        } catch (_: Exception) { false }
    }
}
