package com.purequark.app.feature.extension.runtime.userscript

import android.os.Handler
import android.os.Looper
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.model.HostAccess
import com.purequark.app.feature.extension.runtime.messaging.ExtensionSessionMailbox
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.WeakHashMap

/** Native t0 is preferred; a URL-guarded isolate callback can recover missed current documents. */
internal class ExtensionUserScriptHost(
    loader: ClassLoader, private val id: String, private val template: String,
    private val mailbox: ExtensionSessionMailbox, private val report: (String) -> Unit,
) : AutoCloseable {
    private class Document(val tab: Int, val revision: Int) {
        val epoch: String = UUID.randomUUID().toString()
        var document = ""; var context: String? = null; var polling = false; var counts = ""
        var missing = 0; var installs = 0; var waiting = false; var readback = ""
    }
    private val main = Handler(Looper.getMainLooper())
    private val uc = ExtensionUcUserScriptTargets(loader)
    private val token = UUID.randomUUID().toString().replace("-", "")
    private val slot = "__pqExtension_$token"
    private val key = UUID.randomUUID().toString()
    private val nativeId = "purequark_extension_$token"
    private val documents = WeakHashMap<Any, Document>()
    private var revision = 0
    private var source = ""
    private var scripts = JSONArray()
    private var state = ExtensionUiState()
    private var closed = false
    private var settling = false
    init { check(activeOwner == null) { "UC user script validation currently supports one extension world" }; activeOwner = this }

    fun configure(scripts: JSONArray, world: JSONObject) {
        checkMain(); check(!closed)
        val next = JSONObject().put("id", id).put("slot", slot).put("key", key).put("revision", revision + 1)
            .put("messaging", world.optBoolean("messaging"))
        val compiled = ExtensionUserScriptBundle.compile(template, next, scripts)
        val origins = origins()
        if (scripts.length() == 0 || origins.isEmpty()) uc.remove(nativeId) else uc.register(nativeId, compiled, origins)
        // Registration updates affect future documents. Do not re-run an admitted current document.
        documents.entries.filter { it.value.document.isEmpty() }.map { it.key }.forEach(::invalidate)
        this.scripts = JSONArray(scripts.toString()); source = compiled; revision++
        settling = true
        val committedRevision = revision
        main.postDelayed({ if (revision == committedRevision) settling = false }, 250)
        report("BUNDLE revision=$revision registrations=${scripts.length()} nativeRequested=${scripts.length() > 0 && origins.isNotEmpty()} scope=top_frame admission=host timing=document_start_deferred")
    }
    fun policy(value: ExtensionUiState) {
        checkMain()
        fun signature(input: ExtensionUiState) = input.extensions.firstOrNull { it.id == id }?.let {
            listOf(it.enabled, it.userScriptsAllowed, it.access, it.sites, it.hosts, it.packageGeneration)
        }
        if (state.developerMode == value.developerMode && state.blockedSites == value.blockedSites && signature(state) == signature(value)) return
        state = value
        documents.keys.toList().filter { uc.privateMode(it) || !allowed(uc.url(it)) }.forEach(::invalidate)
        if (closed) return
        val origins = origins()
        if (scripts.length() == 0 || origins.isEmpty()) uc.remove(nativeId) else uc.register(nativeId, source, origins)
        report("POLICY enabled=${record()?.enabled == true} userScripts=${record()?.userScriptsAllowed == true} nativeRequested=${scripts.length() > 0 && origins.isNotEmpty()}")
    }
    private fun record(): ExtensionRecord? = state.extensions.firstOrNull { it.id == id }
    private fun origins(): List<String> = when {
        record()?.let { com.purequark.app.feature.extension.runtime.ExtensionRuntime.canEnable(state, it) && it.enabled && it.userScriptsAllowed } != true -> emptyList()
        record()?.access == HostAccess.ALL_SITES -> listOf("*")
        record()?.access == HostAccess.ON_SITE -> record()?.sites.orEmpty().filter { it !in state.blockedSites }.map { "$it/*" }
        else -> emptyList()
    }
    private fun allowed(url: String): Boolean = ExtensionUserScriptPolicy.allowed(state, record(), url, privateMode = false)
    private fun current(web: Any, value: Document, epoch: String): Boolean =
        !closed && documents[web] === value && value.epoch == epoch
    fun observe(web: Any, tab: Int) {
        checkMain(); if (closed || settling || scripts.length() == 0) return
        if (uc.privateMode(web) || !allowed(uc.url(web))) { invalidate(web); return }
        val value = documents.getOrPut(web) { Document(tab, revision) }
        if (value.polling || value.waiting) return
        value.polling = true
        poll(web, value, value.epoch)
    }
    fun invalidate(web: Any) {
        checkMain()
        val value = documents.remove(web) ?: return
        value.context?.let(mailbox::detachUserDocument)
        value.polling = false
        if (value.document.isNotEmpty()) try {
            uc.evaluate(web, "(()=>{const api=globalThis[${JSONObject.quote(slot)}];const current=api?.exchange(${JSONObject.quote(key)},${JSONObject.quote(value.document)},[]);if(current&&!current.stale)api.close(${JSONObject.quote(key)});})()") {}
        } catch (error: Exception) { report("DOCUMENT_CLOSE_FAILED type=${error.javaClass.simpleName}") }
    }
    private fun exchange(messages: JSONArray, document: String): String = """
        (()=>{const api=globalThis[${JSONObject.quote(slot)}],status=globalThis[${JSONObject.quote(slot + "_status")}];
        if(status?.state==='initialization_failed')return JSON.stringify(status);
        if(!api||!api.isAlive())return JSON.stringify({state:api?'closed':'missing',revision:status?.revision||0});
        const value=api.exchange(${JSONObject.quote(key)},${JSONObject.quote(document)},$messages);
        return JSON.stringify(value?{state:'present',revision:api.revision,...value}:{state:'unavailable'});})()
    """.trimIndent()
    private fun evaluate(web: Any, value: Document, epoch: String, phase: String, code: String,
                         receive: (JSONObject) -> Unit) {
        var returned = false
        try {
            uc.evaluate(web, code) { raw -> main.post {
                if (returned || !current(web, value, epoch)) return@post
                returned = true
                val sample = try { ExtensionUserScriptReadback.decode(raw) }
                catch (error: Exception) { fail(web, value, "CALLBACK_INVALID", phase, error.javaClass.simpleName); return@post }
                if (sample == null) { fail(web, value, "CALLBACK_EMPTY", phase); return@post }
                try { receive(sample) }
                catch (error: Exception) { fail(web, value, "DOCUMENT_FAILED", phase, error.javaClass.simpleName) }
            } }
            main.postDelayed({
                if (!returned && current(web, value, epoch)) { returned = true; fail(web, value, "CALLBACK_TIMEOUT", phase) }
            }, 3000)
        } catch (error: Exception) { fail(web, value, "EVALUATE_FAILED", phase, error.javaClass.simpleName) }
    }
    private fun fail(web: Any, value: Document, kind: String, phase: String, type: String = "none") {
        report("$kind tab=${value.tab} phase=$phase type=$type")
        invalidate(web)
        // Keep a terminal marker until the next navigation/policy change, avoiding layout-triggered retry loops.
        documents[web] = value.apply { waiting = true }
    }
    private fun poll(web: Any, value: Document, epoch: String) {
        if (!current(web, value, epoch) || value.waiting) return
        if (uc.privateMode(web) || !allowed(uc.url(web))) { invalidate(web); return }
        val outgoing = value.context?.let(mailbox::drainUserDocument) ?: JSONArray()
        evaluate(web, value, epoch, "read", exchange(outgoing, value.document)) { sample ->
            val result = sample.optString("state")
            if (result != value.readback) {
                value.readback = result
                report("READBACK tab=${value.tab} state=${label(result)}")
            }
            when {
                result == "initialization_failed" -> fail(web, value, "BOOTSTRAP_FAILED", label(sample.optString("phase")), label(sample.optString("type")))
                result in setOf("missing", "closed") -> {
                    if (value.installs < 2) install(web, value, epoch)
                    else if (++value.missing >= 24) {
                        value.waiting = true; value.polling = false
                        report("WAIT_NAVIGATION tab=${value.tab} reason=isolated_bundle_missing fallbackAttempts=${value.installs}")
                    } else again(web, value, epoch)
                }
                result != "present" -> fail(web, value, "READBACK_REJECTED", label(result))
                sample.optBoolean("stale") || sample.optInt("revision") != value.revision -> {
                    invalidate(web); observe(web, value.tab)
                }
                else -> admit(web, value, epoch, sample)
            }
        }
    }
    private fun install(web: Any, value: Document, epoch: String) {
        val expected = uc.url(web)
        if (uc.privateMode(web) || !allowed(expected)) { invalidate(web); return }
        value.installs++
        report("FALLBACK_BEGIN tab=${value.tab} attempt=${value.installs} world=isolate timing=host_callback")
        val code = """
            (()=>{if(window!==top||location.href!==${JSONObject.quote(expected)})return JSON.stringify({state:'url_changed'});
            $source
            return ${exchange(JSONArray(), "")};})()
        """.trimIndent()
        evaluate(web, value, epoch, "install", code) { sample ->
            if (uc.privateMode(web) || !allowed(uc.url(web)) || uc.url(web) != expected) { invalidate(web); return@evaluate }
            report("FALLBACK_RESULT tab=${value.tab} state=${label(sample.optString("state"))} revisionMatches=${sample.optInt("revision") == value.revision}")
            if (sample.optString("state") == "initialization_failed")
                fail(web, value, "BOOTSTRAP_FAILED", label(sample.optString("phase")), label(sample.optString("type")))
            else if (sample.optString("state") == "url_changed") invalidate(web)
            else again(web, value, epoch)
        }
    }
    private fun admit(web: Any, value: Document, epoch: String, sample: JSONObject) {
        val url = sample.getString("url")
        if (uc.privateMode(web) || !allowed(url) || url.substringBefore('#') != uc.url(web).substringBefore('#')) {
            fail(web, value, "DOCUMENT_REJECTED", "url_or_permission"); return
        }
        val document = sample.getString("document")
        check(document.matches(Regex("[a-f0-9]{32}")))
        if (value.document.isEmpty()) {
            value.document = document
            value.context = mailbox.attachUserDocument(value.tab, document, url)
            report("DOCUMENT tab=${value.tab} frame=top nativeFrame=false admitted=true")
        }
        check(value.document == document)
        value.missing = 0
        value.context?.let { mailbox.sendUserDocument(it, sample.getJSONArray("messages")) }
        if (!sample.optBoolean("authorized")) uc.evaluate(web,
            "globalThis[${JSONObject.quote(slot)}]?.authorize(${JSONObject.quote(key)},${JSONObject.quote(value.document)})") {}
        val counts = "registrationsStarted=${sample.optInt("started")} registrationsCompleted=${sample.optInt("completed")} registrationsFailed=${sample.optInt("failed")}"
        if (counts != value.counts) { value.counts = counts; report("EXECUTION tab=${value.tab} $counts scope=top_frame") }
        again(web, value, epoch)
    }
    private fun again(web: Any, value: Document, epoch: String) { main.postDelayed({ poll(web, value, epoch) }, 250) }
    private fun label(value: String): String = value.takeIf { it.matches(Regex("[A-Za-z_]{1,48}")) } ?: "unknown"
    override fun close() {
        checkMain(); if (closed) return; closed = true
        try { documents.keys.toList().forEach(::invalidate); uc.remove(nativeId) }
        finally { if (activeOwner === this) activeOwner = null }
    }
    private fun checkMain() { check(Looper.myLooper() == Looper.getMainLooper()) }
    private companion object { var activeOwner: ExtensionUserScriptHost? = null }
}
