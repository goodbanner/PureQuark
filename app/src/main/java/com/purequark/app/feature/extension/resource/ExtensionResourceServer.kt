package com.purequark.app.feature.extension.resource

import com.purequark.app.feature.extension.runtime.storage.ExtensionLocalStorage
import com.purequark.app.feature.extension.runtime.storage.ExtensionStorageRpc
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.net.Socket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.TimeUnit

/** Manual single-extension runtime transport. A fresh loopback origin is allocated per session. */
internal class ExtensionResourceServer(
    private val resource: (String) -> File?,
    private val generated: (String, String) -> Pair<String, ByteArray>?,
    storage: ExtensionLocalStorage,
    private val report: (String) -> Unit = {},
) : AutoCloseable {
    @Volatile private var sessionRpc: ((JSONObject) -> JSONObject)? = null
    fun bindSession(handler: (JSONObject) -> JSONObject) { check(sessionRpc == null); sessionRpc = handler }
    @Volatile private var networkRpc: ((JSONObject) -> JSONObject)? = null
    fun bindNetwork(handler: (JSONObject) -> JSONObject) { check(networkRpc == null); networkRpc = handler }
    private val token = UUID.randomUUID().toString()
    private val storageRpc = ExtensionStorageRpc(storage, report)
    private val reopenedRpc = ExtensionStorageRpc(storage.reopened(), report)
    private val stopped = java.util.concurrent.atomic.AtomicBoolean()
    private val connections = ExtensionHttpConnections(::RequestInput, ::serve, report)
    val origin: String = "http://127.0.0.1:${connections.port}"
    val base: String = "$origin/$token/"
    init {
        connections.start()
    }

    private fun serve(socket: Socket, connection: Long, input: RequestInput): Boolean {
        repeat(1024) {
            socket.soTimeout = READ_TIMEOUT_MS
            if (stopped.get() || !serveRequest(socket, connection, input)) return false
            input.reset()
            if (!input.buffered) return true
        }
        return false
    }

    private fun serveRequest(socket: Socket, connection: Long, input: RequestInput): Boolean {
        var requestKeepAlive = false
        var keepAlive = false
        var method = "unknown"
        var route = "unknown"
        var expect = "none"
        var requestId = -1L
        fun facts(): String = "connection=$connection stage=${input.stage} method=$method route=$route " +
                "expect=$expect request=$requestId headerBytes=${input.headerBytes} " +
                "receivedBytes=${input.bodyBytes} expectedBytes=${input.expectedBytes} elapsedMs=${input.elapsedMs}"
        fun respond(code: Int, type: String = "text/plain", bytes: ByteArray = ByteArray(0), cacheAsset: Boolean = false) {
            input.stage = "response"
            keepAlive = requestKeepAlive && code == 200
            reply(socket, code, type, bytes, keepAlive, cacheAsset)
            if (route == "background_import") report("HTTP_BACKGROUND status=$code bytes=${bytes.size} ${facts()}")
        }
        fun dispatch() {
            try {
                val firstLine = input.requestLine()
                if (firstLine == null) { report("HTTP_IDLE outcome=closed ${facts()}"); return }
                val request = firstLine.split(' ')
                method = request[0].takeIf { it in setOf("GET", "POST") } ?: "other"
                val headers = mutableMapOf<String, String>()
                var done = false
                repeat(40) {
                    if (!done) {
                        val row = input.headerLine()
                        if (row.isEmpty()) done = true
                        else {
                            val key = row.substringBefore(':').lowercase(java.util.Locale.ROOT)
                            check(row.contains(':') && key.isNotEmpty() && key.all {
                                it in 'a'..'z' || it in '0'..'9' || it in "!#$%&'*+-.^_|~" || it.code == 96
                            }) { "Invalid header" }
                            check(key !in headers) { "Duplicate header" }
                            headers[key] = row.substringAfter(':').trim()
                        }
                    }
                }
                input.stage = "validate"
                expect = when (headers["expect"]?.lowercase(java.util.Locale.ROOT)) {
                    null -> "none"
                    "100-continue" -> "continue"
                    else -> "other"
                }
                val raw = request.getOrNull(1).orEmpty()
                if (!done || request.size != 3 || request[2] !in setOf("HTTP/1.0", "HTTP/1.1")) {
                    report("HTTP_REJECTED reason=malformed_request ${facts()}"); respond(400); return
                }
                if (headers["host"] != "127.0.0.1:${connections.port}" ||
                    !raw.startsWith("/$token/") || headers.containsKey("transfer-encoding")) {
                    report("HTTP_REJECTED reason=authority_or_framing authority=${headers["host"] == "127.0.0.1:${connections.port}"} " +
                            "token=${raw.startsWith("/$token/")} framing=${headers.containsKey("transfer-encoding")} ${facts()}"); respond(404); return
                }
                requestKeepAlive = request[2] == "HTTP/1.1" && headers["connection"]?.split(',')?.none { it.trim().equals("close", true) } != false
                val path = ExtensionResourcePath.request(raw.removePrefix("/$token/"))
                if (path == null) { respond(404); return }
                route = when (path) {
                    "ext/background.js" -> "background_import"
                    "_pq/storage" -> "storage"
                    "_pq/storage-reopen" -> "storage_reopen"
                    "_pq/session" -> "session"
                    "_pq/network" -> "network"
                    else -> if (path.startsWith("ext/")) "asset" else "internal"
                }
                if (request[0] == "POST" && route in setOf("storage", "storage_reopen", "session", "network")) {
                    if (headers["origin"] != origin) {
                        val kind = if (headers["origin"] == null) "missing" else if (headers["origin"] == "null") "opaque" else "other"
                        report("ORIGIN_REJECTED kind=$kind ${facts()}")
                        respond(403, "application/json", """{"ok":false,"code":"origin_rejected"}""".toByteArray()); return
                    }
                    val size = headers["content-length"]?.takeIf { it.matches(Regex("[0-9]+")) }?.toIntOrNull() ?: 0
                    if (size !in 1..(1024 * 1024)) {
                        report("HTTP_REJECTED reason=content_length ${facts()}"); respond(400); return
                    }
                    input.expectedBytes = size
                    if (expect == "other" || (expect == "continue" && request[2] != "HTTP/1.1")) {
                        report("HTTP_REJECTED reason=expectation ${facts()}"); respond(417); return
                    }
                    if (route !in setOf("session", "network")) report("HTTP_REQUEST ${facts()}")
                    // Validate authority, origin and body bounds before asking the client to send its body.
                    if (expect == "continue") {
                        socket.getOutputStream().apply { write("HTTP/1.1 100 Continue\r\n\r\n".toByteArray(Charsets.US_ASCII)); flush() }
                        report("HTTP_CONTINUE ${facts()}")
                    }
                    val bytes = input.body(size)
                    input.stage = "body_json"
                    val call = JSONObject(bytes.toString(Charsets.UTF_8))
                    requestId = call.optLong("requestId", -1).takeIf { it in 0..9007199254740991L } ?: -1
                    if (route !in setOf("session", "network")) report("HTTP_BODY ${facts()}")
                    if (route == "network") {
                        val response = try { checkNotNull(networkRpc).invoke(call) }
                        catch (_: Exception) { JSONObject().put("ok", false).put("code", "network_rejected") }
                        respond(200, "application/json", response.toString().toByteArray()); return
                    }
                    if (route == "session") {
                        val begin = System.nanoTime()
                        val response = try { checkNotNull(sessionRpc) { "Session unavailable" }.invoke(call) }
                        catch (_: Exception) { JSONObject().put("ok", false).put("code", "session_rejected") }
                        val rpcMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - begin)
                        if (rpcMs >= 1000) {
                            val operation = call.optString("op").takeIf { it.matches(Regex("[A-Za-z]{1,24}")) } ?: "unknown"
                            report("HTTP_SESSION_SLOW op=$operation rpcMs=$rpcMs ${facts()}")
                        }
                        respond(200, "application/json", response.toString().toByteArray()); return
                    }
                    if (route == "storage_reopen" && call.optString("method") !in setOf("get", "getKeys", "getBytesInUse")) {
                        respond(403, "application/json", """{"ok":false,"code":"read_only_reopen"}""".toByteArray()); return
                    }
                    input.stage = "dispatch"
                    val response = (if (route == "storage_reopen") reopenedRpc else storageRpc).handle(call)
                    respond(200, "application/json", response.toString().toByteArray()); return
                }
                if (headers.containsKey("expect")) {
                    report("HTTP_REJECTED reason=expectation ${facts()}"); respond(417); return
                }
                if (request[0] != "GET") { respond(405); return }
                if (headers["content-length"]?.let { it.toLongOrNull() != 0L } == true) { respond(400); return }
                input.stage = "resource"
                val dynamic = generated(path, base)
                if (dynamic != null) { respond(200, dynamic.first, dynamic.second); return }
                val name = path.takeIf { it.startsWith("ext/") }?.removePrefix("ext/")
                val file = name?.let(resource)
                if (file == null) { respond(404); return }
                check(file.length() <= 32L * 1024 * 1024)
                respond(200, mime(name), file.readBytes(), cacheAsset = true)
            } catch (_: SocketTimeoutException) {
                keepAlive = false
                if (stopped.get()) return
                if (input.stage == "idle") {
                    // No HTTP request exists yet. Do not put an unsolicited 400 on a browser preconnection.
                    report("HTTP_IDLE outcome=timeout ${facts()}")
                } else {
                    report("HTTP_TIMEOUT ${facts()}")
                    if (input.stage != "response") try { respond(408) } catch (_: Exception) { /* Client disconnected. */ }
                }
            } catch (_: EOFException) {
                keepAlive = false
                if (!stopped.get()) report("HTTP_DISCONNECTED ${facts()}")
            } catch (_: SocketException) {
                keepAlive = false
                if (!stopped.get()) report("HTTP_DISCONNECTED ${facts()}")
            } catch (error: Exception) {
                keepAlive = false
                if (stopped.get()) return
                report("HTTP_FAILURE type=${error.javaClass.simpleName} ${facts()}")
                if (input.stage != "response") try { respond(400) } catch (_: Exception) { /* Client disconnected. */ }
            }
        }
        dispatch()
        return keepAlive
    }

    private fun reply(socket: Socket, code: Int, type: String, bytes: ByteArray, keepAlive: Boolean, cacheAsset: Boolean) {
        val policy = "default-src 'none'; script-src 'self' 'unsafe-eval'; style-src 'self' 'unsafe-inline'; " +
                // The original stylesheet embeds its icon and text fonts as data URLs.
                // The original offscreen document returns local object URLs for the worker to read.
                "font-src 'self' data:; img-src 'self' data:; connect-src 'self' blob:; worker-src 'self'; frame-src 'self'; object-src 'none'; base-uri 'none'; form-action 'none'"
        val reason = when (code) {
            200 -> "OK"
            400 -> "Bad Request"
            403 -> "Forbidden"
            404 -> "Not Found"
            405 -> "Method Not Allowed"
            408 -> "Request Timeout"
            417 -> "Expectation Failed"
            else -> "Unavailable"
        }
        val header = "HTTP/1.1 $code $reason\r\nContent-Type: $type\r\n" +
                "Content-Length: ${bytes.size}\r\nCache-Control: ${if (cacheAsset) "private, max-age=3600, immutable" else "no-store"}\r\nConnection: ${if (keepAlive) "keep-alive" else "close"}\r\n" +
                "X-Content-Type-Options: nosniff\r\nReferrer-Policy: no-referrer\r\nContent-Security-Policy: $policy\r\n\r\n"
        socket.getOutputStream().apply { write(header.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
    }

    /** Separate idle preconnections from bounded header/body reads; never log raw request data. */
    private class RequestInput(private val socket: Socket) {
        private val input = BufferedInputStream(socket.getInputStream())
        val buffered: Boolean get() = input.available() > 0
        private var started = System.nanoTime()
        private var deadline = 0L
        var stage: String = "idle"
        var headerBytes: Int = 0
            private set
        var bodyBytes: Int = 0
            private set
        var expectedBytes: Int = 0
        val elapsedMs: Long get() = (System.nanoTime() - started) / 1000000

        fun reset() {
            stage = "idle"; headerBytes = 0; bodyBytes = 0; expectedBytes = 0
            deadline = 0; started = System.nanoTime()
            socket.soTimeout = 1000
        }

        fun requestLine(): String? {
            val first = input.read()
            if (first < 0) return null
            headerBytes++
            stage = "request_line"
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS.toLong())
            return line(first)
        }

        fun headerLine(): String { stage = "headers"; return line() }

        private fun limitRead() {
            val remaining = deadline - System.nanoTime()
            if (remaining <= 0) throw SocketTimeoutException("Request read deadline")
            socket.soTimeout = ((remaining + 999999) / 1000000).toInt().coerceIn(1, READ_TIMEOUT_MS)
        }

        private fun line(first: Int? = null): String {
            val output = ByteArrayOutputStream()
            var pending = first
            while (output.size() < 4096) {
                limitRead()
                val value = pending ?: input.read().also { if (it >= 0) headerBytes++ }
                pending = null
                if (value < 0) throw EOFException("Incomplete headers")
                check(headerBytes <= 32768) { "Headers too large" }
                if (value == 10) return output.toString("US-ASCII").removeSuffix("\r")
                output.write(value)
            }
            error("Header too long")
        }

        fun body(size: Int): ByteArray {
            stage = "body"
            deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(READ_TIMEOUT_MS.toLong())
            val bytes = ByteArray(size)
            while (bodyBytes < size) {
                limitRead()
                val read = input.read(bytes, bodyBytes, size - bodyBytes)
                if (read < 0) throw EOFException("Incomplete body")
                bodyBytes += read
            }
            return bytes
        }
    }

    private fun mime(path: String): String = when (path.substringAfterLast('.').lowercase(java.util.Locale.ROOT)) {
        "js", "mjs" -> "application/javascript; charset=utf-8"
        "html" -> "text/html; charset=utf-8"
        "css" -> "text/css; charset=utf-8"
        "json" -> "application/json; charset=utf-8"
        "png" -> "image/png"
        "svg" -> "image/svg+xml"
        "woff2" -> "font/woff2"
        else -> "application/octet-stream"
    }

    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        connections.close()
    }

    /** Await only from the setup/cleanup executor, never the browser's UI thread. */
    fun awaitStopped(): Boolean = connections.awaitStopped()

    private companion object {
        const val READ_TIMEOUT_MS = 3000
    }
}
