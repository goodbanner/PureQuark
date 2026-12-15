package com.purequark.app.debug.browser.messaging

import org.json.JSONObject
import java.util.UUID

/** Fixture-scoped capabilities and replay checks; not native frame/world attestation. */
internal class MessageProbePolicy(val token: String, val generation: Int, val port: Int) {
    val capabilities = ROLES.associateWith { random() }
    private val documents = mutableMapOf<String, String>()
    private val sequences = mutableMapOf<String, Int>()

    fun url(role: String): String =
        "http://${if (role == "top" || role == "same") "127.0.0.1" else "localhost"}:$port/$token/$role"

    fun validate(data: JSONObject): String {
        if (data.optString("channel") != token) return "channel"
        if (data.optInt("generation", -1) != generation) return "stale_generation"
        val role = data.optString("role")
        val capability = capabilities[role] ?: return "role"
        if (data.optString("capability") != capability) return "capability"
        val document = data.optString("document")
        if (!document.matches(Regex("[a-f0-9]{32}"))) return "document_format"
        if (documents[role] != null && documents[role] != document) return "document_conflict"
        return "valid"
    }

    fun accept(data: JSONObject): String {
        val valid = validate(data)
        if (valid != "valid") return valid
        val role = data.getString("role")
        val document = data.getString("document")
        val sequence = EVENTS[data.optString("event")] ?: return "event"
        if (data.optInt("sequence", -1) != sequence) return "sequence"
        if (sequence == 1 && documents[role] == null) documents[role] = document
        if (documents[role] != document) return "document_conflict"
        val previous = sequences[role] ?: 0
        if (sequence <= previous) return "replay"
        if (sequence != previous + 1) return "out_of_order"
        sequences[role] = sequence
        return "accepted"
    }

    companion object {
        val ROLES = setOf("top", "same", "cross", "dynamic")
        val EVENTS = mapOf("start" to 1, "end" to 2, "load" to 3)
        fun random(): String = UUID.randomUUID().toString().replace("-", "")
    }
}
