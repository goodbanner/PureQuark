package com.purequark.app.feature.extension.runtime.network

import com.purequark.app.feature.extension.runtime.userscript.ExtensionScriptMatch
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URI
import java.net.SocketTimeoutException
import java.util.Base64
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Bounded extension HTTP transport. Every redirect is independently checked against host grants. */
internal class ExtensionNetworkRequests(
    private val hosts: List<String>,
    private val declaredPermissions: List<String> = listOf("storage", "tabs", "userScripts", "offscreen"),
    private val report: (String) -> Unit = {},
) : AutoCloseable {
    private class Request {
        val created: Long = System.nanoTime()
        @Volatile var connection: HttpURLConnection? = null
        @Volatile var result: JSONObject? = null
        val cancelled = AtomicBoolean()
    }
    private val requests = ConcurrentHashMap<String, Request>()
    private val workers = ThreadPoolExecutor(0, 4, 15, TimeUnit.SECONDS, SynchronousQueue()) { task ->
        Thread(task, "PureQuark-ExtensionNetwork").apply { isDaemon = true }
    }
    @Volatile private var enabled = false
    @Volatile private var closed = false
    @Volatile private var cookies: ExtensionCookieStore? = null
    fun bindCookies(store: ExtensionCookieStore) { cookies = store }
    @Volatile private var event: ((String, JSONObject) -> Unit)? = null
    @Volatile private var initiator = ""
    fun bindEvents(origin: String, observer: (String, JSONObject) -> Unit) { initiator = origin; event = observer }

    fun policy(allowed: Boolean) {
        enabled = allowed
        if (!allowed) { requests.values.forEach(::cancel); requests.clear() }
    }
    @Synchronized fun handle(call: JSONObject): JSONObject {
        check(!closed) { "Network session closed" }
        if (call.optString("op") == "permissions") {
            val requested = call.optJSONObject("value") ?: JSONObject()
            val origins = requested.optJSONArray("origins") ?: JSONArray()
            val permissions = requested.optJSONArray("permissions") ?: JSONArray()
            val supported = declaredPermissions.filter { it in setOf("storage", "tabs", "userScripts", "offscreen", "webRequest", "webNavigation", "declarativeNetRequestWithHostAccess") }.toSet()
            val contains = enabled && (0 until origins.length()).all { index ->
                val pattern = origins.optString(index)
                hosts.any { grant ->
                    grant == pattern || grant == "<all_urls>" &&
                            runCatching { ExtensionScriptMatch.validate(pattern); pattern.startsWith("http") || pattern.startsWith("*://") }.getOrDefault(false)
                }
            } && (0 until permissions.length()).all { permissions.optString(it) in supported }
            return JSONObject().put("ok", true).put("contains", contains)
                .put("permissions", JSONArray(if (enabled) supported.toList() else emptyList()))
                .put("origins", JSONArray(if (enabled) hosts else emptyList()))
        }
        val id = call.getString("id")
        check(id.matches(Regex("[a-f0-9-]{36}"))) { "Invalid network request" }
        return when (call.getString("op")) {
            "start" -> {
                check(enabled) { "Extension network disabled" }
                requests.entries.removeIf { entry ->
                    if (System.nanoTime() - entry.value.created > 45000000000L) { cancel(entry.value); true } else false
                }
                check(!requests.containsKey(id) && requests.size < 4) { "Network request limit" }
                val input = JSONObject(call.toString())
                val item = Request()
                requests[id] = item
                try { workers.execute {
                    val start = System.nanoTime()
                    val result = try { execute(input, item) }
                    catch (_: SocketTimeoutException) { failure("timeout") }
                    catch (_: InterruptedException) { failure("abort") }
                    catch (error: Exception) {
                        failure(if (item.cancelled.get()) "abort" else (error as? Rejected)?.code ?: "network")
                    }
                    item.result = result
                    if (!result.optBoolean("ok")) event?.invoke("webRequest.onErrorOccurred", JSONObject()
                        .put("requestId", id).put("url", input.optString("url")).put("method", input.optString("method", "GET"))
                        .put("type", "xmlhttprequest").put("tabId", -1).put("frameId", -1).put("parentFrameId", -1)
                        .put("initiator", initiator).put("timeStamp", System.currentTimeMillis()).put("error", "net::ERR_FAILED"))
                    report("NETWORK_RESULT ok=${result.optBoolean("ok")} code=${result.optString("code", "ok")} " +
                            "status=${result.optInt("status")} elapsedMs=${(System.nanoTime() - start) / 1000000}")
                } } catch (error: java.util.concurrent.RejectedExecutionException) { requests.remove(id); throw error }
                JSONObject().put("ok", true)
            }
            "poll" -> {
                val item = requests[id] ?: error("Network request expired")
                val result = item.result
                if (result == null) JSONObject().put("ok", true).put("pending", true)
                else { requests.remove(id); result }
            }
            "cancel" -> {
                requests.remove(id)?.let(::cancel)
                JSONObject().put("ok", true)
            }
            else -> error("Unknown network operation")
        }
    }
    private class Rejected(val code: String) : Exception(code)
    private fun reject(code: String): Nothing = throw Rejected(code)
    private fun failure(code: String) = JSONObject().put("ok", false).put("code", code)
    private fun checkUrl(value: String): URI {
        val uri = URI(value)
        if (uri.scheme !in setOf("http", "https") || uri.host == null || uri.rawUserInfo != null ||
            uri.rawFragment != null || value.length > 8192 || uri.port !in -1..65535) reject("url")
        if (hosts.none { ExtensionScriptMatch.matches(it, value) }) reject("host_permission")
        return uri
    }
    private fun execute(call: JSONObject, item: Request): JSONObject {
        val credentials = call.optString("credentials", "same-origin")
        if (credentials !in setOf("omit", "include", "same-origin")) reject("credentials_unavailable")
        val cookieStore = if (credentials == "include") cookies ?: reject("credentials_unavailable") else null
        // URLConnection can consult a process-wide cookie handler; never silently inherit host credentials.
        if (CookieHandler.getDefault() != null) reject("ambient_cookies_unavailable")
        val initial = checkUrl(call.getString("url"))
        var uri = initial
        fun emit(name: String, extra: JSONObject = JSONObject()) {
            extra.put("requestId", call.getString("id")).put("url", uri.toString()).put("method", call.optString("method", "GET"))
                .put("type", "xmlhttprequest").put("tabId", -1).put("frameId", -1).put("parentFrameId", -1)
                .put("initiator", initiator).put("timeStamp", System.currentTimeMillis())
            event?.invoke("webRequest.$name", extra)
        }
        val method = call.optString("method", "GET").uppercase(Locale.ROOT)
        if (method !in setOf("GET", "HEAD", "POST", "PUT", "DELETE", "OPTIONS")) reject("method")
        val body = Base64.getDecoder().decode(call.optString("body"))
        if (body.size > 512 * 1024 || body.isNotEmpty() && method in setOf("GET", "HEAD")) reject("body")
        val headers = call.optJSONArray("headers") ?: JSONArray()
        if (headers.length() > 64) reject("headers")
        val timeout = call.optInt("timeoutMs", 30000).coerceIn(1, 30000)
        val deadline = System.nanoTime() + timeout * 1000000L
        fun remaining(): Int {
            if (item.cancelled.get() || !enabled || closed) throw InterruptedException()
            val millis = (deadline - System.nanoTime()) / 1000000
            if (millis <= 0) throw SocketTimeoutException()
            return millis.toInt().coerceAtLeast(1)
        }
        repeat(6) {
            remaining()
            emit("onBeforeRequest")
            val connection = uri.toURL().openConnection() as HttpURLConnection
            item.connection = connection
            try {
                connection.instanceFollowRedirects = false
                connection.useCaches = false
                connection.connectTimeout = remaining()
                connection.readTimeout = remaining()
                connection.requestMethod = method
                connection.setRequestProperty("Accept-Encoding", "identity")
                cookieStore?.get(uri.toString())?.takeIf { it.isNotBlank() }?.let { connection.setRequestProperty("Cookie", it) }
                for (index in 0 until headers.length()) {
                    val pair = headers.getJSONArray(index)
                    val name = pair.getString(0)
                    val value = pair.getString(1)
                    if (!name.matches(Regex("[!#$%&'*+.^_`|~0-9A-Za-z-]+")) || value.length > 8192 ||
                        value.any { it == '\r' || it == '\n' || it == '\u0000' }) reject("headers")
                    val key = name.lowercase(Locale.ROOT)
                    if (key in setOf("cookie", "cookie2", "authorization", "proxy-authorization", "host", "origin", "referer",
                            "connection", "content-length", "transfer-encoding", "accept-encoding") ||
                        key.startsWith("sec-") || key.startsWith("proxy-")) reject("header_unavailable")
                    connection.setRequestProperty(name, value)
                }
                remaining()
                if (body.isNotEmpty()) {
                    connection.doOutput = true
                    connection.setFixedLengthStreamingMode(body.size)
                    connection.outputStream.use { it.write(body) }
                }
                val status = connection.responseCode
                val observedHeaders = JSONArray()
                connection.headerFields.forEach { (name, values) -> if (name != null && !name.equals("set-cookie", true) && !name.equals("set-cookie2", true)) values.forEach { observedHeaders.put(JSONObject().put("name", name).put("value", it)) } }
                emit("onHeadersReceived", JSONObject().put("statusCode", status).put("responseHeaders", observedHeaders))
                if (cookieStore != null) connection.headerFields.forEach { (name, values) ->
                    if (name.equals("set-cookie", true)) values.forEach { cookieStore.set(uri.toString(), it) }
                }
                if (status in setOf(301, 302, 303, 307, 308)) {
                    if (call.optString("redirect", "follow") != "follow") reject("redirect_unavailable")
                    val next = checkUrl(uri.resolve(connection.getHeaderField("Location") ?: reject("redirect")).toString())
                    // Anonymous delegated requests retain the existing conservative redirect boundary.
                    // A script-level @connect grant is narrower than the extension's host permissions.
                    if (credentials == "omit" && (next.scheme != initial.scheme || next.host != initial.host || next.port != initial.port))
                        reject("cross_origin_redirect_unavailable")
                    // Never forward a Cookie header: the destination's cookie jar is queried independently.
                    if (method !in setOf("GET", "HEAD")) reject("redirect_method_unavailable")
                    emit("onBeforeRedirect", JSONObject().put("statusCode", status).put("redirectUrl", next.toString()).put("responseHeaders", observedHeaders))
                    uri = next
                } else {
                    emit("onResponseStarted", JSONObject().put("statusCode", status).put("responseHeaders", observedHeaders))
                    val responseHeaders = JSONArray()
                    connection.headerFields.forEach { (key, values) ->
                        if (key != null && !key.equals("set-cookie", true) && !key.equals("set-cookie2", true))
                            values.forEach { value -> responseHeaders.put(JSONArray().put(key).put(value)) }
                    }
                    val bytes = ByteArrayOutputStream()
                    (if (status >= 400) connection.errorStream else connection.inputStream)?.use { input ->
                        val buffer = ByteArray(8192)
                        while (true) {
                            connection.readTimeout = remaining()
                            val count = input.read(buffer)
                            if (count < 0) break
                            if (bytes.size() + count > 2 * 1024 * 1024) reject("response_too_large")
                            bytes.write(buffer, 0, count)
                        }
                    }
                    remaining()
                    emit("onCompleted", JSONObject().put("statusCode", status))
                    return JSONObject().put("ok", true).put("status", status).put("statusText", connection.responseMessage ?: "")
                        .put("url", uri.toString()).put("headers", responseHeaders)
                        .put("body", Base64.getEncoder().encodeToString(bytes.toByteArray()))
                }
            } finally { connection.disconnect(); item.connection = null }
        }
        reject("redirect_limit")
    }
    private fun cancel(item: Request) {
        item.cancelled.set(true)
        item.connection?.disconnect()
    }
    @Synchronized override fun close() {
        closed = true; enabled = false
        requests.values.forEach(::cancel); requests.clear(); workers.shutdownNow()
    }
}
