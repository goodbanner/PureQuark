package com.purequark.app.debug.browser

import java.io.Closeable
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Loopback only, random path, fixed GET routes, bounded workers/requests, no filesystem access. */
internal class BrowserProbeServer @JvmOverloads constructor(
    private val token: String,
    private val render: (String, String, Int) -> String = BrowserProbePages::html,
    private val roles: Set<String> = BrowserProbePages.roles,
    private val maxRequests: Int = 48,
) : Closeable {
    private val closed = AtomicBoolean(false)
    private val accepted = AtomicInteger()
    private val served = AtomicInteger()
    private val rejected = AtomicInteger()
    private val failed = AtomicInteger()
    private val server = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    private val workers = Executors.newFixedThreadPool(2) { action ->
        Thread(action, "PureQuark-ProbeHTTP").apply { isDaemon = true }
    }
    val port: Int = server.localPort
    val url: String = "http://127.0.0.1:$port/$token/top"

    init {
        require(maxRequests in 16..256)
        Thread({
            try {
                while (!closed.get() && accepted.get() < maxRequests) {
                    val client = server.accept()
                    accepted.incrementAndGet()
                    client.soTimeout = 1500
                    try {
                        workers.execute { client.use { serve(it) } }
                    } catch (_: java.util.concurrent.RejectedExecutionException) {
                        client.close()
                        break
                    }
                }
            } catch (_: Exception) {
                // Closing a session interrupts accept; no retry loop.
            } finally { close() }
        }, "PureQuark-ProbeAccept").apply { isDaemon = true }.start()
    }

    fun statistics(): String = "accepted=${accepted.get()} served=${served.get()} rejected=${rejected.get()} " +
            "failed=${failed.get()} limit=$maxRequests capReached=${accepted.get() >= maxRequests} closed=${closed.get()}"

    private fun serve(client: Socket) {
        try {
            val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
            val request = line(reader) ?: return
            var host = ""
            var complete = false
            repeat(24) {
                if (!complete) {
                    val header = line(reader) ?: return
                    if (header.isEmpty()) complete = true
                    else if (header.startsWith("Host:", ignoreCase = true)) host = header.substringAfter(':').trim()
                }
            }
            val parts = request.split(' ')
            val route = parts.getOrNull(1)
            val role = route?.removePrefix("/$token/")
            val allowed = complete && parts.size == 3 && parts[0] == "GET" &&
                    parts[2] == "HTTP/1.1" && host in setOf("127.0.0.1:$port", "localhost:$port") &&
                    role in roles && route == "/$token/$role"
            val body = if (allowed) render(checkNotNull(role), token, port) else "Probe route unavailable"
            val bytes = body.toByteArray(Charsets.UTF_8)
            val status = if (allowed) "200 OK" else "404 Not Found"
            val headers = "HTTP/1.1 $status\r\nContent-Type: text/html; charset=utf-8\r\n" +
                    "Cache-Control: no-store\r\nConnection: close\r\nContent-Length: ${bytes.size}\r\n\r\n"
            client.getOutputStream().apply { write(headers.toByteArray(Charsets.US_ASCII)); write(bytes); flush() }
            if (allowed) served.incrementAndGet() else rejected.incrementAndGet()
        } catch (_: Exception) {
            failed.incrementAndGet()
            // A disconnected fixture must not affect the browser.
        }
    }

    private fun line(reader: java.io.Reader): String? {
        val value = StringBuilder()
        while (value.length < 2048) {
            val next = reader.read()
            if (next < 0) return null
            if (next == 10) return value.toString().removeSuffix("\r")
            value.append(next.toChar())
        }
        return null
    }

    override fun close() {
        if (!closed.compareAndSet(false, true)) return
        try { server.close() } catch (_: Exception) { /* Already closed. */ }
        workers.shutdownNow()
    }
}
