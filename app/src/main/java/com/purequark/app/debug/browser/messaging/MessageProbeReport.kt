package com.purequark.app.debug.browser.messaging

import android.util.Log
import android.webkit.ConsoleMessage
import com.purequark.app.debug.ModuleLog
import org.json.JSONObject

/** Redact payloads/capabilities; acceptance describes fixture policy, never world identity. */
internal class MessageProbeReport {
    var replies: ReplyProbe? = null
    private val lines = ArrayDeque<String>()
    private val events = mutableMapOf<String, MutableSet<String>>()
    private val rejected = mutableMapOf<String, Int>()
    private val sources = mutableMapOf<String, MutableSet<String>>()
    private var messages = 0
    var firstMessage: String? = null
        private set
    val ready = mutableSetOf<String>()
    private val sampled = mutableSetOf<String>()
    private val leaks = mutableSetOf<String>()

    fun log(stage: String, facts: String) {
        val line = "BROWSER_MESSAGE_$stage revision=2 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
        if (lines.size >= 200) lines.removeFirst()
        lines.addLast(line.removePrefix("BROWSER_MESSAGE_"))
    }

    fun begin(generation: Int) {
        events.clear(); rejected.clear(); sources.clear(); ready.clear(); sampled.clear(); leaks.clear(); firstMessage = null
        log("ROUND", "generation=$generation nativeFrameIdentity=false nativeWorldIdentity=false")
    }

    fun page(generation: Int, stage: String, data: JSONObject) {
        val role = data.optString("role")
        if (data.optInt("generation", -1) != generation || role !in MessageProbePages.ROLES) return
        if (stage == "page_ready") ready += role
        if (stage == "all_frame") sampled += role
        if (data.optBoolean("mainConsoleSawCredential")) leaks += role
        log("PAGE", "generation=$generation stage=$stage role=$role mainConsoleSawCredential=${role in leaks} " +
            "replyTransportSeen=${data.optInt("replyTransportSeen")} replyPlaintextSeen=${data.optBoolean("replyPlaintextSeen")}")
    }

    fun console(policy: MessageProbePolicy, message: ConsoleMessage): Boolean {
        val raw = message.message() ?: return false
        val prefix = MessageProbeScripts.prefix(policy.token)
        if (!raw.startsWith(prefix)) return false
        if (++messages > 128) return true
        val body = raw.removePrefix(prefix)
        if (body.length > 2048) { log("REJECT", "reason=oversized"); return true }
        val data = try { JSONObject(body) } catch (_: Exception) { log("REJECT", "reason=json"); return true }
        if (data.optString("event") == "reply_status") { replies?.status(policy, data); return true }
        val decision = policy.accept(data)
        val role = data.optString("role").takeIf { it in MessageProbePolicy.ROLES } ?: "invalid"
        val event = data.optString("event").takeIf { it in MessageProbePolicy.EVENTS } ?: "invalid"
        val sourceMatches = message.sourceId() == MessageProbeScripts.source(policy.token)
        if (decision == "accepted") {
            replies?.request(data)
            events.getOrPut(event) { mutableSetOf() } += role
            if (firstMessage == null && event == "start") firstMessage = body
        } else rejected[decision] = (rejected[decision] ?: 0) + 1
        sources.getOrPut(decision) { mutableSetOf() } += "${message.sourceId()}:${message.lineNumber()}:${message.messageLevel().name}"
        log("RECEIVED", "generation=${policy.generation} claimedRole=$role event=$event decision=$decision " +
            "sourceMatches=$sourceMatches line=${message.lineNumber()} level=${message.messageLevel().name} owner=owned_client")
        return true
    }

    fun summary(generation: Int) {
        fun roles(values: Collection<String>) = values.sorted().joinToString(",").ifEmpty { "none" }
        val missing = MessageProbePolicy.ROLES - events["start"].orEmpty()
        val overlap = sources["accepted"].orEmpty().intersect(sources["capability"].orEmpty())
        log("RESULT", "generation=$generation startMissing=${roles(missing)} " +
            "endMissing=${roles(MessageProbePolicy.ROLES - events["end"].orEmpty())} " +
            "loadMissing=${roles(MessageProbePolicy.ROLES - events["load"].orEmpty())} " +
            "forgeryRejected=${rejected["capability"] ?: 0} replayRejected=${rejected["replay"] ?: 0} " +
            "staleRejected=${rejected["stale_generation"] ?: 0} " +
            "pageMissing=${roles(MessageProbePages.ROLES - sampled)} mainConsoleLeaks=${roles(leaks)} metadataOverlap=${overlap.isNotEmpty()} " +
            "nativeFrameIdentity=false nativeWorldIdentity=false")
    }

    fun text(): String = lines.joinToString("\n")
    fun clearPayload() { firstMessage = null }
}
