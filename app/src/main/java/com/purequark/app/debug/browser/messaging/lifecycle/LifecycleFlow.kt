package com.purequark.app.debug.browser.messaging.lifecycle

import android.os.Handler
import com.purequark.app.debug.browser.BrowserProbeTargets
import org.json.JSONObject

/** Coordinator-driven navigation; does not claim to observe native frame lifecycle. */
internal class LifecycleFlow(
    private val ledger: LifecycleLedger,
    private val target: BrowserProbeTargets,
    private val main: Handler,
    private val report: LifecycleReport,
    private val complete: (Boolean) -> Unit,
    private val boundary: (Int) -> Unit = {},
) {
    private var finished = false
    private var phase = 0
    private var attempts = 0
    private var replyWait = 0
    private val retired = mutableListOf<LifecycleLedger.Request>()
    private val replayed = mutableSetOf<String>()
    private val policy: LifecyclePolicy get() = ledger.policy

    fun start() {
        boundary(0)
        LifecyclePolicy.ROLES.forEach { ledger.expect(it, it) }
        target.load(policy.url("top")); later(2000) { checkPhase() }
    }

    fun message(data: JSONObject) {
        if (finished) return
        if (policy.authenticate(data) != "valid") { report.error("authentication"); return }
        val role = data.getString("role")
        when (data.optString("kind")) {
            "hello" -> {
                val document = ledger.hello(data)
                if (document == null) { report.error("hello_rejected"); return }
                report.log("DOCUMENT", "phase=$phase role=$role path=${document.path} binding=module_generated")
                deliver(LifecycleCipher.packet(policy, document, document.hello, "bound", "bound"))
            }
            "bound" -> if (!ledger.bind(data)) report.error("binding_rejected")
            "request" -> {
                val request = ledger.request(data)
                if (request == null) { report.error("request_rejected"); return }
                report.log("REQUEST", "phase=$phase role=$role case=${request.case} pending=${ledger.pending}")
                val delay = when (request.case) { "normal_a" -> 650L; "normal_b" -> 100L; "normal_c" -> 350L; "timeout" -> 200L; else -> null }
                if (delay != null) later(delay) {
                    val outcome = if (request.case == "timeout") "timeout" else "ok"
                    if (ledger.transition(request, outcome)) {
                        val packet = LifecycleCipher.packet(policy, request.document, request.id, "reply", outcome)
                        deliver(packet)
                        if (request.case == "normal_a") later(250) { deliver(packet) }
                    }
                }
                if (request.case in setOf("timeout", "cancel")) later(1100) {
                    report.log("LATE_PROBE", "phase=$phase role=$role case=${request.case} state=${request.state} settled=${request.settled ?: "none"}")
                    deliver(LifecycleCipher.packet(policy, request.document, request.id, "reply", "ok"))
                }
            }
            "cancel" -> {
                val request = ledger.cancel(data)
                report.log("CANCEL", "phase=$phase role=$role matched=${request != null}")
                if (request == null) report.error("cancel_rejected")
                else deliver(LifecycleCipher.packet(policy, request.document, request.id, "reply", "cancelled"))
            }
            "status" -> {
                val accepted = ledger.status(data)
                val result = data.optString("result").takeIf { it in setOf("settled", "late_ignored", "stale_document") } ?: "invalid"
                val outcome = data.optString("outcome").takeIf { it in setOf("ok", "timeout", "cancelled") } ?: "none"
                report.log("STATUS", "phase=$phase role=$role result=$result outcome=$outcome accepted=$accepted")
                if (!accepted) {
                    val request = ledger.requests[data.optString("request")]
                    report.log("STATUS_REJECTED", "phase=$phase role=$role case=${request?.case ?: "unknown"} state=${request?.state ?: "unknown"} settled=${request?.settled ?: "none"}")
                    report.error("status_rejected")
                }
            }
            else -> report.error("unsupported_or_invalid_message")
        }
    }

    private fun checkPhase() {
        val expected = when (phase) {
            0 -> mapOf("same" to "same", "cross" to "cross", "dynamic" to "dynamic")
            1 -> mapOf("same" to "same")
            2 -> mapOf("same" to "same_next")
            3 -> mapOf("cross" to "cross_next")
            else -> mapOf("dynamic" to "dynamic")
        }
        val absent = expected.keys.filter { ledger.active[it]?.path != expected[it] }
        val missing = ledger.missing()
        if (absent.isNotEmpty() || ledger.active.size != 4 || missing != "none") {
            if (++attempts <= 12) { later(500) { checkPhase() }; return }
            report.log("INCOMPLETE", "phase=$phase absent=${absent.joinToString(",").ifEmpty { "none" }} missing=$missing")
            report.error("phase_timeout"); finish(false); return
        }
        val newlyRetired = retired.filter { replayed.add(it.id) }
        newlyRetired.forEach { deliver(LifecycleCipher.packet(policy, it.document, it.id, "reply", "ok")) }
        target.evaluate("all", LifecycleScripts.inspect()) { }
        replyWait = 0
        later(if (newlyRetired.isEmpty()) 250 else 500) { advance() }
    }

    private fun advance() {
        if (retired.any { !it.staleRejected }) {
            if (++replyWait <= 12) { later(500) { advance() }; return }
            report.error("old_document_not_rejected"); finish(false); return
        }
        report.log("PHASE", "phase=$phase complete=true ${ledger.summary()} missing=${ledger.missing()}")
        if (phase == 4) { finish(report.summary(ledger)); return }
        val role = when (phase) { 0, 1 -> "same"; 2 -> "cross"; else -> "dynamic" }
        val command = when (phase) { 0 -> "same_reload"; 1 -> "same_next"; 2 -> "cross_next"; else -> "recreate" }
        val path = when (phase) { 0 -> "same"; 1 -> "same_next"; 2 -> "cross_next"; else -> "dynamic" }
        val invalidated = ledger.retire(role); retired += invalidated
        if (invalidated.size != 1 || invalidated.single().case != "held") { report.error("retire_count"); finish(false); return }
        ledger.expect(role, path); phase++; attempts = 0
        boundary(phase)
        report.log("NAVIGATION", "phase=$phase role=$role action=$command invalidated=${invalidated.size} source=fixture_coordinator")
        if (command == "recreate") {
            target.evaluate("main", LifecycleScripts.command("remove")) { }
            later(350) { target.evaluate("main", LifecycleScripts.command("recreate")) { } }
        } else target.evaluate("main", LifecycleScripts.command(command)) { }
        later(2000) { checkPhase() }
    }

    private fun deliver(packet: JSONObject) { target.evaluate("all", LifecycleScripts.transport(policy.token, packet)) { } }
    private fun finish(pass: Boolean) {
        if (finished) return
        finished = true
        complete(pass)
    }
    private fun later(delay: Long, action: () -> Unit) { main.postDelayed({
        if (finished) return@postDelayed
        try { action() } catch (error: Throwable) { report.error("callback_${(error.cause ?: error).javaClass.simpleName}"); finish(false) }
    }, delay) }
}
