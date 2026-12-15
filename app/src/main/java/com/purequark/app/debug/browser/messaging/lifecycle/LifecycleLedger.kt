package com.purequark.app.debug.browser.messaging.lifecycle

import com.purequark.app.debug.browser.messaging.MessageProbePolicy
import org.json.JSONObject

/** Main-thread-owned bounded fixture state; navigation invalidation is coordinator supplied. */
internal class LifecycleLedger(val policy: LifecyclePolicy) {
    data class Document(val role: String, val path: String, val id: String, val session: String, val hello: String,
        var bound: Boolean = false, val order: MutableList<String> = mutableListOf())
    data class Request(val document: Document, val id: String, val case: String, var state: String = "pending",
        var settled: String? = null, var ignored: Boolean = false, var staleRejected: Boolean = false)
    private val expected = mutableMapOf<String, String>()
    private val seen = mutableSetOf<String>()
    val active = mutableMapOf<String, Document>()
    val requests = mutableMapOf<String, Request>()
    var rejected = 0
        private set
    val pending: Int get() = requests.values.count { it.state == "pending" }

    fun expect(role: String, path: String) {
        require(path in LifecyclePolicy.PATHS && policy.role(path) == role)
        check(role !in active)
        expected[role] = path
    }

    fun hello(data: JSONObject): Document? {
        val role = data.optString("role"); val id = data.optString("document")
        if (policy.authenticate(data) != "valid" || expected[role] != data.optString("path") ||
            role in active || id in seen || seen.size >= 12) { rejected++; return null }
        val document = Document(role, data.getString("path"), id, MessageProbePolicy.random(), data.getString("request"))
        seen += id; expected.remove(role); active[role] = document
        return document
    }

    fun document(data: JSONObject): Document? = active[data.optString("role")]?.takeIf {
        policy.authenticate(data) == "valid" && it.path == data.optString("path") &&
            it.id == data.optString("document") && it.session == data.optString("session")
    }

    fun bind(data: JSONObject): Boolean {
        val document = document(data) ?: return reject()
        if (document.bound || data.optString("request") != document.hello) return reject()
        document.bound = true; return true
    }

    fun request(data: JSONObject): Request? {
        val document = document(data)
        val id = data.optString("request"); val case = data.optString("case")
        if (document == null || !document.bound || case !in LifecyclePolicy.CASES || id in requests || requests.size >= 48 ||
            requests.values.any { it.document === document && it.case == case }) { rejected++; return null }
        return Request(document, id, case).also { requests[id] = it }
    }

    fun transition(request: Request, outcome: String): Boolean {
        if (requests[request.id] !== request || request.state != "pending" || active[request.document.role] !== request.document ||
            outcome !in setOf("ok", "timeout", "cancelled")) return false
        request.state = outcome; return true
    }

    fun cancel(data: JSONObject): Request? {
        val document = document(data) ?: return null
        return requests[data.optString("request")]?.takeIf {
            it.document === document && it.case == "cancel" && transition(it, "cancelled")
        }
    }

    fun status(data: JSONObject): Boolean {
        val document = document(data) ?: return reject()
        val request = requests[data.optString("request")] ?: return reject()
        return when (data.optString("result")) {
            "settled" -> {
                if (request.document !== document || request.settled != null || request.state !in setOf("ok", "timeout", "cancelled") ||
                    data.optString("outcome") != request.state) reject()
                else { request.settled = request.state; document.order += request.case; true }
            }
            "late_ignored" -> {
                if (request.document !== document || request.settled == null || request.ignored ||
                    request.case !in setOf("normal_a", "timeout", "cancel")) reject()
                else { request.ignored = true; true }
            }
            "stale_document" -> {
                if (request.document === document || request.document.role != document.role || request.state != "invalidated" || request.staleRejected) reject()
                else { request.staleRejected = true; true }
            }
            else -> reject()
        }
    }

    fun retire(role: String): List<Request> {
        val document = active.remove(role) ?: return emptyList()
        return requests.values.filter { it.document === document && it.state == "pending" }.onEach { it.state = "invalidated" }
    }

    fun missing(): String = active.values.flatMap { document ->
        val rows = requests.values.filter { it.document === document }
        val failures = LifecyclePolicy.CASES.filter { case -> rows.none { it.case == case } }.map { "${document.role}:request_$it" }.toMutableList()
        if (!document.bound) failures += "${document.role}:bound"
        rows.filter { it.case != "held" && it.settled == null }.forEach { failures += "${document.role}:settle_${it.case}" }
        rows.filter { it.case in setOf("normal_a", "timeout", "cancel") && !it.ignored }.forEach { failures += "${document.role}:late_${it.case}" }
        if (document.order.filter { it.startsWith("normal_") } != listOf("normal_b", "normal_c", "normal_a")) failures += "${document.role}:order"
        failures
    }.joinToString(",").ifEmpty { "none" }

    fun summary(): String = "documents=${seen.size} requests=${requests.size} pending=$pending " +
        "settled=${requests.values.count { it.settled != null }} ignored=${requests.values.count { it.ignored }} " +
        "staleRejected=${requests.values.count { it.staleRejected }} rejected=$rejected"
    fun clear() { expected.clear(); seen.clear(); active.clear(); requests.clear() }
    private fun reject(): Boolean { rejected++; return false }
}
