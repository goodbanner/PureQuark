package com.purequark.app.debug.browser.messaging

import com.purequark.app.debug.browser.BrowserProbeTargets
import org.json.JSONObject

/** Track one request per role; native scope and encrypted delivery remain separate outcomes. */
internal class ReplyProbe(private val log: (String, String) -> Unit) {
    private val requests = mutableMapOf<String, JSONObject>()
    private val outcomes = mutableMapOf<String, MutableSet<String>>()
    private var previous = emptyList<JSONObject>()
    private var current = emptyList<JSONObject>()

    fun begin() { requests.clear(); outcomes.clear(); current = emptyList() }

    fun request(data: JSONObject) {
        if (data.optString("event") == "start") requests[data.getString("role")] = JSONObject(data.toString())
    }

    fun status(policy: MessageProbePolicy, data: JSONObject) {
        val valid = policy.validate(data)
        val role = data.optString("role")
        val test = data.optString("test")
        val outcome = data.optString("outcome")
        if (valid != "valid" || test != "setup" && role !in requests || test !in TESTS || outcome !in OUTCOMES) {
            log("REPLY_REJECT", "generation=${policy.generation} reason=${if (valid != "valid") valid else "shape"}"); return
        }
        outcomes.getOrPut("$test:$outcome") { mutableSetOf() } += role
        log("REPLY_STATUS", "generation=${policy.generation} claimedRole=$role test=$test outcome=$outcome nativeFrameIdentity=false")
    }

    fun native(policy: MessageProbePolicy, target: BrowserProbeTargets) {
        current = requests.values.map { ReplyProbeCipher.packet(policy, it) }
        current.forEach { packet ->
            val probe = JSONObject(packet.toString()).put("mode", "native").put("test", "native")
            target.evaluate("isolate", ReplyProbeScripts.native(policy.token, probe)) { }
        }
        previous.forEach { old ->
            val probe = JSONObject(old.toString()).put("mode", "native").put("test", "native_stale")
            target.evaluate("isolate", ReplyProbeScripts.native(policy.token, probe)) { }
        }
        log("REPLY_SENT", "generation=${policy.generation} mode=native_isolate requested=${current.size}")
    }

    fun encrypted(policy: MessageProbePolicy, target: BrowserProbeTargets) {
        target.evaluate("all", ReplyProbeScripts.transport(policy.token, current)) { }
        log("REPLY_SENT", "generation=${policy.generation} mode=encrypted_page_transport requested=${current.size} nativeFrameTargeted=false")
    }

    fun negative(policy: MessageProbePolicy, target: BrowserProbeTargets) {
        val duplicate = current.map { JSONObject(it.toString()).put("test", "duplicate") }
        val stale = previous.map { JSONObject(it.toString()).put("test", "stale") }
        val wrong = current.map { JSONObject(it.toString()).put("document", "0".repeat(32)).put("test", "wrong_document") }
        val damaged = current.map { JSONObject(it.toString()).put("cipher", "AAAA").put("test", "tampered") }
        target.evaluate("all", ReplyProbeScripts.transport(policy.token, duplicate + stale + wrong + damaged)) { }
    }

    fun summary(generation: Int) {
        fun missing(key: String) = (MessageProbePolicy.ROLES - outcomes[key].orEmpty()).sorted().joinToString(",").ifEmpty { "none" }
        log("REPLY_RESULT", "generation=$generation nativeMissing=${missing("native:native_reached")} " +
            "encryptedMissing=${missing("encrypted:accepted")} duplicateMissing=${missing("duplicate:duplicate")} " +
            "wrongDocumentMissing=${missing("wrong_document:wrong_document")} tamperMissing=${missing("tampered:decrypt_failed")} " +
            "staleMissing=${if (generation == 1) "not_tested" else missing("stale:stale_generation")} " +
            "nativeStaleMissing=${if (generation == 1) "not_tested" else missing("native_stale:stale_generation")} nativeFrameTargeted=false")
        previous = current.map { JSONObject(it.toString()) }
    }

    fun close() { requests.clear(); outcomes.clear(); current = emptyList(); previous = emptyList() }

    private companion object {
        val TESTS = setOf("setup", "native", "native_stale", "encrypted", "duplicate", "stale", "wrong_document", "tampered")
        val OUTCOMES = setOf("crypto_unavailable", "native_reached", "accepted", "stale_generation", "wrong_document", "duplicate", "decrypt_failed", "inner_mismatch")
    }
}
