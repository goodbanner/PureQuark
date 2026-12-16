package com.purequark.app.feature.extension.runtime.messaging

import com.purequark.app.feature.extension.runtime.tabs.ExtensionTabRegistry
import com.purequark.app.feature.extension.runtime.diagnostics.ExtensionFaultReporter
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/** Bounded local transport. Roles and context IDs are allocated by the session host. */
internal class ExtensionSessionMailbox(
    private val hostKey: String,
    private val page: String,
    private val tabs: ExtensionTabRegistry,
    private val report: (String) -> Unit = {},
) : AutoCloseable {
    private data class Client(val key: String, var id: String, val nonce: String? = null, val path: String, val ticket: String,
                              val queue: ArrayDeque<JSONObject> = ArrayDeque(), var seen: Long = System.nanoTime(),
                              var sequence: Long = 0, var response: JSONObject? = null, var processing: Boolean = false, var wake: Boolean = false)
    private val clients = linkedMapOf<String, Client>()
    private class UserDocument(val queue: ArrayDeque<JSONObject> = ArrayDeque())
    private val userDocuments = linkedMapOf<String, UserDocument>()
    @Volatile private var scriptHandler: ((String, Any?) -> Any)? = null
    fun bindUserScripts(handler: (String, Any?) -> Any) { check(scriptHandler == null); scriptHandler = handler }
    fun attachUserDocument(tab: Int, document: String, url: String): String = locked {
        check(!closed && userDocuments.size < 64)
        val id = UUID.randomUUID().toString()
        userDocuments[id] = UserDocument()
        enqueueBackend(JSONObject().put("kind", "attachUser").put("context", id).put("tab", tab).put("document", document).put("url", url))
        id
    }
    fun detachUserDocument(id: String) = locked {
        if (userDocuments.remove(id) != null && !closed) enqueueBackend(JSONObject().put("kind", "detach").put("context", id))
    }
    fun drainUserDocument(id: String): JSONArray = locked { userDocuments[id]?.let { drain(it.queue) } ?: JSONArray() }
    fun sendUserDocument(id: String, messages: JSONArray) = locked {
        check(!closed && id in userDocuments && messages.length() <= 64)
        for (index in 0 until messages.length()) enqueueBackend(JSONObject().put("kind", "message").put("context", id).put("data", messages.getJSONObject(index)))
    }
    private val backendQueue = ArrayDeque<JSONObject>()
    private var backendClaimed = false
    private var closed = false
    private var ready = false
    private var heartbeats = 0L
    private var facts = JSONObject()
    private var lastHostBeat = 0L
    private var hostSequence = 0L
    private var hostResponse: JSONObject? = null
    private var hostProcessing = false
    private var hostWake = false
    private val backendId = UUID.randomUUID().toString()
    private val faults = ExtensionFaultReporter(report)
    private var offscreenState = ""
    private var lifecycleAcknowledged = false
    private var lifecycleHandler: (() -> Unit)? = null
    fun bindLifecycle(handler: () -> Unit) { lifecycleHandler = handler }
    private val lock = java.util.concurrent.locks.ReentrantLock()
    private val changed = lock.newCondition()
    @Volatile private var browserHandler: ((String, JSONObject) -> Any)? = null
    @Volatile private var pageValidator: ((String, String) -> Boolean)? = null
    private var extension: String? = null
    fun bindIdentity(id: String) { extension = id }
    fun bindBrowser(handler: (String, JSONObject) -> Any) { browserHandler = handler }
    fun bindPages(validator: (String, String) -> Boolean) { pageValidator = validator }
    fun detachPage(ticket: String) = locked {
        clients.values.filter { it.ticket == ticket }.toList().forEach { client -> clients.remove(client.key);detach(client) }
        changed.signalAll()
    }
    fun browserEvent(name: String, details: JSONObject) = locked {
        if (!closed) enqueueBackend(JSONObject().put("kind", "browserEvent").put("name", name).put("details", details))
    }

    fun handle(call: JSONObject): JSONObject {
        if (call.optString("op") == "browser") {
            locked { check(!closed && call.optString("key") == hostKey) { "Invalid host" } }
            return try {
                JSONObject().put("ok", true).put("value", checkNotNull(browserHandler).invoke(call.getString("method"), call.optJSONObject("argument") ?: JSONObject()))
            } catch (error: Exception) {
                val cause = if (error is java.util.concurrent.ExecutionException) error.cause ?: error else error
                val method = call.optString("method").takeIf { it.matches(Regex("[A-Za-z.]{1,80}")) } ?: "unknown"
                report("BROWSER_API_FAILED method=$method type=${cause.javaClass.simpleName}")
                JSONObject().put("ok", false).put("error", cause.message?.take(160) ?: "Browser operation failed")
            }
        }
        // Script registration waits for the UI-thread UC commit; never hold the mailbox lock here.
        if (call.optString("op") == "userScripts") {
            locked { check(!closed && call.optString("key") == hostKey) { "Invalid host" } }
            return try {
                val value = checkNotNull(scriptHandler) { "User script host unavailable" }.invoke(call.getString("method"), call.opt("argument"))
                JSONObject().put("ok", true).put("value", value)
            } catch (error: Exception) {
                val cause = if (error is java.util.concurrent.ExecutionException) error.cause ?: error else error
                report("USERSCRIPT_API_FAILED method=${call.optString("method").takeIf { it.matches(Regex("[A-Za-z]{1,32}")) } ?: "unknown"} type=${cause.javaClass.simpleName}")
                JSONObject().put("ok", false).put("error", cause.message?.take(160) ?: "User script operation failed")
            }
        }
        return locked {
            val op = call.optString("op")
            val host = op == "host" && call.has("sequence")
            if (host) check(!closed && call.optString("key") == hostKey) { "Invalid host" }
            val client = if (op in setOf("exchange", "reset") && call.has("sequence"))
                clients[call.optString("key")] ?: error("Extension page expired") else null
            while (host && hostProcessing || client?.processing == true) {
                changed.awaitNanos(java.util.concurrent.TimeUnit.SECONDS.toNanos(1))
                check(!closed) { "Session closed" }
            }
            if (host) hostProcessing = true
            if (client != null) client.processing = true
            try { handleLocked(call) }
            finally {
                if (host) hostProcessing = false
                if (client != null) client.processing = false
                if (host || client != null) changed.signalAll()
            }
        }
    }
    private fun handleLocked(call: JSONObject): JSONObject {
        check(!closed) { "Session closed" }
        expire()
        return when (call.optString("op")) {
            "wake" -> {
                if (call.optString("key") == hostKey) hostWake = true
                else checkNotNull(clients[call.optString("key")]) { "Invalid client" }.wake = true
                changed.signalAll()
                JSONObject().put("ok", true)
            }
            "attach" -> {
                val requested = call.optString("page", page)
                check(if (pageValidator == null) requested == page && !call.has("page")
                    else pageValidator?.invoke(requested, call.optString("ticket")) == true) { "Invalid extension page ticket" }
                val nonce = call.optString("nonce").takeIf { it.matches(Regex("[a-f0-9]{32}")) }
                val existing = nonce?.let { value -> clients.values.firstOrNull { it.nonce == value && it.path == requested } }
                if (existing != null) {
                    existing.seen = System.nanoTime()
                    return JSONObject().put("ok", true).put("key", existing.key).put("context", existing.id).put("backend", backendId)
                }
                check(clients.size < 4) { "Too many extension pages" }
                val client = Client(UUID.randomUUID().toString(), UUID.randomUUID().toString(), nonce, requested, call.optString("ticket"))
                clients[client.key] = client
                enqueueBackend(JSONObject().put("kind", "attach").put("context", client.id).put("path", requested))
                report("CLIENT_ATTACHED clients=${clients.size} backend=$backendId")
                JSONObject().put("ok", true).put("key", client.key).put("context", client.id).put("backend", backendId)
            }
            "host" -> {
                check(call.optString("key") == hostKey) { "Invalid host" }
                if (call.has("sequence")) {
                    val sequence = call.getLong("sequence")
                    if (sequence == hostSequence && hostResponse != null) {
                        report("TRANSPORT_REPLAY role=host sequence=$sequence")
                        return JSONObject(checkNotNull(hostResponse).toString())
                    }
                    check(sequence == hostSequence + 1) { "Invalid host sequence" }
                }
                val first = !backendClaimed
                backendClaimed = true; heartbeats++
                lastHostBeat = System.nanoTime()
                val wasReady = ready
                if (call.has("ready")) ready = call.optBoolean("ready")
                if (wasReady != ready) changed.signalAll()
                call.optJSONObject("facts")?.takeIf { it.toString().length <= 24000 }?.let {
                    facts = JSONObject(it.toString()); faults.update(facts)
                    if (!lifecycleAcknowledged && facts.optBoolean("lifecycleDelivered")) {
                        lifecycleAcknowledged = true; lifecycleHandler?.invoke()
                    }
                    facts.optJSONObject("offscreen")?.let { document ->
                        val state = "active=${document.optBoolean("active")} creating=${document.optBoolean("creating")} " +
                            "created=${document.optLong("created").coerceIn(0, 9007199254740991L)} " +
                            "closed=${document.optLong("closed").coerceIn(0, 9007199254740991L)} " +
                            "binary=${document.optLong("binary").coerceIn(0, 9007199254740991L)}"
                        if (state != offscreenState) { offscreenState = state; report("OFFSCREEN $state") }
                    }
                }
                val deliveries = call.optJSONArray("deliveries") ?: JSONArray()
                check(deliveries.length() <= 128)
                for (index in 0 until deliveries.length()) {
                    val delivery = deliveries.getJSONObject(index)
                    val context = delivery.optString("context")
                    val queue = clients.values.firstOrNull { it.id == context }?.queue ?: userDocuments[context]?.queue ?: continue
                    enqueue(queue, delivery.getJSONObject("data"))
                }
                if (call.optBoolean("wait") && backendQueue.isEmpty() && deliveries.length() == 0 && !hostWake)
                    changed.awaitNanos(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(500))
                hostWake = false
                check(!closed)
                if (first || heartbeats % 300 == 0L) report("HEARTBEAT backend=$backendId ready=$ready clients=${clients.size} beats=$heartbeats")
                JSONObject().put("ok", true).put("backend", backendId).put("messages", drain(backendQueue))
                    .put("tabs", tabs.snapshot(call.optLong("tabSequence", -1), extension)).also { response ->
                        if (call.has("sequence")) { hostSequence = call.getLong("sequence"); hostResponse = JSONObject(response.toString()) }
                    }
            }
            "exchange" -> {
                val client = clients[call.optString("key")] ?: error("Extension page expired")
                check(pageValidator == null || pageValidator?.invoke(client.path, client.ticket) == true) { "Extension page ticket expired" }
                client.seen = System.nanoTime()
                cached(client, call)?.let { return it }
                val messages = call.optJSONArray("messages") ?: JSONArray()
                check(messages.length() <= 128)
                for (index in 0 until messages.length()) enqueueBackend(JSONObject().put("kind", "message")
                    .put("context", client.id).put("data", messages.getJSONObject(index)))
                if (call.optBoolean("wait") && client.queue.isEmpty() && messages.length() == 0 && call.optBoolean("ready") == ready && !client.wake)
                    changed.awaitNanos(java.util.concurrent.TimeUnit.MILLISECONDS.toNanos(500))
                client.wake = false
                check(!closed && clients[client.key] === client)
                val alive = backendClaimed && System.nanoTime() - lastHostBeat < java.util.concurrent.TimeUnit.SECONDS.toNanos(10)
                JSONObject().put("ok", true).put("backend", backendId).put("ready", ready && alive).put("alive", alive)
                    .put("messages", drain(client.queue)).put("beats", heartbeats).put("facts", facts).also { cache(client, call, it) }
            }
            "tabs" -> JSONObject().put("ok", true).put("snapshot", tabs.snapshot(extension = extension))
            "detach" -> {
                clients.remove(call.optString("key"))?.let { detach(it) }
                JSONObject().put("ok", true)
            }
            "reset" -> {
                val client = clients[call.optString("key")] ?: error("Extension page expired")
                cached(client, call)?.let { return it }
                client.seen = System.nanoTime(); client.queue.clear()
                enqueueBackend(JSONObject().put("kind", "detach").put("context", client.id))
                client.id = UUID.randomUUID().toString()
                enqueueBackend(JSONObject().put("kind", "attach").put("context", client.id).put("path", client.path))
                JSONObject().put("ok", true).also { cache(client, call, it) }
            }
            else -> error("Invalid session operation")
        }
    }
    private fun cached(client: Client, call: JSONObject): JSONObject? {
        if (!call.has("sequence")) return null
        val sequence = call.getLong("sequence")
        if (sequence == client.sequence && client.response != null) {
            report("TRANSPORT_REPLAY role=client sequence=$sequence")
            return JSONObject(checkNotNull(client.response).toString())
        }
        check(sequence == client.sequence + 1) { "Invalid client sequence" }
        return null
    }
    private fun cache(client: Client, call: JSONObject, response: JSONObject) {
        if (!call.has("sequence")) return
        client.sequence = call.getLong("sequence"); client.response = JSONObject(response.toString())
    }
    private fun expire() {
        val deadline = System.nanoTime() - java.util.concurrent.TimeUnit.SECONDS.toNanos(30)
        val expired = clients.values.filter { it.seen < deadline }
        expired.forEach { clients.remove(it.key); detach(it) }
    }
    private fun detach(client: Client) {
        enqueueBackend(JSONObject().put("kind", "detach").put("context", client.id))
        report("CLIENT_DETACHED clients=${clients.size} backend=$backendId alive=$backendClaimed")
    }
    private fun enqueueBackend(value: JSONObject) = enqueue(backendQueue, value)
    private fun enqueue(queue: ArrayDeque<JSONObject>, value: JSONObject) {
        check(queue.size < 256) { "Session queue full" }
        val size = value.toString().toByteArray().size
        check(size <= 1024 * 1024 && queue.sumOf { it.toString().toByteArray().size } + size <= 2 * 1024 * 1024) { "Message queue byte limit" }
        queue += value
        changed.signalAll()
    }
    private fun drain(queue: ArrayDeque<JSONObject>): JSONArray = JSONArray().also { result ->
        var bytes = 0
        while (queue.isNotEmpty() && result.length() < 64) {
            val next = queue.first(); val size = next.toString().toByteArray().size
            if (result.length() > 0 && bytes + size > 1024 * 1024) break
            bytes += size; result.put(queue.removeFirst())
        }
    }
    override fun close() = locked {
        closed = true; ready = false; hostResponse = null; lifecycleHandler = null
        clients.clear(); userDocuments.clear(); backendQueue.clear(); changed.signalAll()
    }
    private inline fun <T> locked(action: () -> T): T {
        lock.lock()
        try { return action() } finally { lock.unlock() }
    }
}
