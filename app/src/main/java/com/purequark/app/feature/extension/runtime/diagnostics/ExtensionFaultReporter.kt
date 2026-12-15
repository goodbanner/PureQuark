package com.purequark.app.feature.extension.runtime.diagnostics

import org.json.JSONObject

/** Logs bounded fault metadata, never exception messages, raw stacks, URLs or script content. */
internal class ExtensionFaultReporter(private val report: (String) -> Unit) {
    private val seen = mutableMapOf<String, Long>()
    private var lastBucket = -1
    fun update(facts: JSONObject) {
        val total = facts.optLong("errorTotal").coerceIn(0, MAX_COUNT)
        val dropped = facts.optLong("droppedFaults").coerceIn(0, MAX_COUNT)
        val bucket = if (total == 0L) 0 else 64 - java.lang.Long.numberOfLeadingZeros(total)
        val groups = facts.optJSONArray("faultGroups")
        if (bucket != lastBucket) {
            lastBucket = bucket
            report("FAULT_SUMMARY total=$total groups=${minOf(groups?.length() ?: 0, 48)} dropped=$dropped")
        }
        for (index in 0 until minOf(groups?.length() ?: 0, 48)) {
            val group = groups?.optJSONObject(index) ?: continue
            fun member(key: String, allowed: Set<String>): String = group.optString(key).takeIf(allowed::contains) ?: "unknown"
            val source = member("source", setOf("background", "page", "host", "offscreen"))
            val code = member("code", setOf("unhandled_rejection", "worker_error", "page_error", "event_listener", "listener", "background_import", "worker_load"))
            val stage = member("stage", setOf("unsupported_api", "api_call", "api_callback", "event_listener", "runtime_message", "background_import"))
            val type = member("type", setOf("Error", "TypeError", "RangeError", "ReferenceError", "SyntaxError", "URIError", "EvalError", "AggregateError", "DOMException", "AbortError", "NetworkError", "TimeoutError"))
            val resource = member("resource", setOf("ext/background.js", "ext/extension.js", "ext/editor.js", "ext/offscreen.js", "_pq/background.js", "_pq/options-bridge.js"))
            val api = group.optString("api").takeIf { it.matches(API) } ?: "unknown"
            val line = group.optLong("line").coerceIn(0, Int.MAX_VALUE.toLong())
            val column = group.optLong("column").coerceIn(0, Int.MAX_VALUE.toLong())
            val count = group.optLong("count").coerceIn(0, MAX_COUNT)
            val key = "source=$source code=$code api=$api stage=$stage type=$type resource=$resource line=$line column=$column"
            val previous = seen[key] ?: 0
            if (count <= previous || seen.size >= 48 && key !in seen) continue
            // First occurrence and exponential milestones retain ongoing failures without log floods.
            if (previous == 0L || java.lang.Long.highestOneBit(count) > java.lang.Long.highestOneBit(previous))
                report("FAULT $key count=$count")
            seen[key] = count
        }
    }
    private companion object {
        const val MAX_COUNT = 9007199254740991L
        val API = Regex("(runtime|storage|tabs|windows|webNavigation|webRequest|action|contextMenus|commands|idle|permissions|extension|i18n|offscreen|userScripts)\\.[A-Za-z][A-Za-z0-9.]{0,70}")
    }
}
