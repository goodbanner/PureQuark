package com.purequark.app.feature.extension.resource

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.nio.channels.SelectionKey
import java.nio.channels.Selector
import java.nio.channels.ServerSocketChannel
import java.nio.channels.SocketChannel
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Idle browser sockets wait on a selector, never inside the HTTP request worker pool. */
internal class ExtensionHttpConnections<T : Any>(
    private val create: (Socket) -> T,
    private val serve: (Socket, Long, T) -> Boolean,
    private val report: (String) -> Unit,
) : AutoCloseable {
    private class Connection<T : Any>(val id: Long, val channel: SocketChannel) {
        var input: T? = null
        var waitingSince = System.nanoTime()
    }
    private val stopped = AtomicBoolean()
    private val selector = Selector.open()
    private val listener = ServerSocketChannel.open().apply {
        configureBlocking(false)
        bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 32)
        register(selector, SelectionKey.OP_ACCEPT)
    }
    val port: Int = (listener.localAddress as InetSocketAddress).port
    private val sockets: MutableSet<SocketChannel> = ConcurrentHashMap.newKeySet()
    private val returning = ConcurrentLinkedQueue<Connection<T>>()
    private val workers = ThreadPoolExecutor(8, 8, 15, TimeUnit.SECONDS, ArrayBlockingQueue(16)) { task ->
        Thread(task, "PureQuark-ExtensionHTTP").apply { isDaemon = true }
    }.apply { allowCoreThreadTimeOut(true) }
    private var sequence = 0L
    private val dispatcher = Thread(::dispatch, "PureQuark-ExtensionAccept").apply { isDaemon = true }

    fun start() { dispatcher.start() }
    private fun disconnect(connection: Connection<T>) {
        sockets.remove(connection.channel)
        try { connection.channel.close() } catch (_: Exception) { /* Already closed. */ }
    }
    private fun accept() {
        while (!stopped.get()) {
            val channel = listener.accept() ?: return
            if (sockets.size >= 64) { channel.close(); report("HTTP_CONNECTION_LIMIT"); continue }
            sockets.add(channel)
            try {
                channel.socket().tcpNoDelay = true
                channel.configureBlocking(false)
                val connection = Connection<T>(++sequence, channel)
                channel.register(selector, SelectionKey.OP_READ, connection)
            } catch (_: Exception) { sockets.remove(channel); channel.close() }
        }
    }
    private fun run(connection: Connection<T>) {
        if (stopped.get()) { disconnect(connection); return }
        try {
            connection.channel.configureBlocking(true)
            workers.execute {
                val keep = try {
                    if (stopped.get()) false else {
                        val input = connection.input ?: create(connection.channel.socket()).also { connection.input = it }
                        serve(connection.channel.socket(), connection.id, input)
                    }
                } catch (_: Exception) { false }
                if (keep && !stopped.get()) {
                    returning.add(connection)
                    selector.wakeup()
                } else disconnect(connection)
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            disconnect(connection)
            if (!stopped.get()) report("HTTP_BUSY connection=${connection.id} active=${workers.activeCount} queued=${workers.queue.size}")
        } catch (_: Exception) { disconnect(connection) }
    }
    private fun dispatch() {
        try {
            while (!stopped.get()) {
                while (true) {
                    val connection = returning.poll() ?: break
                    try {
                        connection.channel.configureBlocking(false)
                        connection.waitingSince = System.nanoTime()
                        connection.channel.register(selector, SelectionKey.OP_READ, connection)
                    } catch (_: Exception) { disconnect(connection) }
                }
                selector.select(200)
                val ready = ArrayList<Connection<T>>()
                val keys = selector.selectedKeys().iterator()
                while (keys.hasNext()) {
                    val key = keys.next(); keys.remove()
                    if (!key.isValid) continue
                    if (key.isAcceptable) accept()
                    else if (key.isReadable) {
                        @Suppress("UNCHECKED_CAST")
                        val connection = key.attachment() as Connection<T>
                        key.cancel(); ready.add(connection)
                    }
                }
                // A channel cannot become blocking until its cancelled registration is deregistered.
                selector.selectNow()
                ready.forEach(::run)
                for (key in selector.keys()) {
                    if (!key.isValid || key.channel() === listener) continue
                    @Suppress("UNCHECKED_CAST")
                    val connection = key.attachment() as Connection<T>
                    if (System.nanoTime() - connection.waitingSince >= TimeUnit.SECONDS.toNanos(3)) {
                        key.cancel(); disconnect(connection)
                    }
                }
            }
        } catch (_: Exception) {
            if (!stopped.get()) report("HTTP_ACCEPT_FAILED")
        } finally { close(); selector.close() }
    }
    override fun close() {
        if (!stopped.compareAndSet(false, true)) return
        listener.close(); selector.wakeup()
        sockets.forEach { try { it.close() } catch (_: Exception) { /* Already closed. */ } }
        sockets.clear(); returning.clear(); workers.shutdownNow()
    }
    fun awaitStopped(): Boolean {
        dispatcher.join(1000)
        return workers.awaitTermination(5, TimeUnit.SECONDS) && !dispatcher.isAlive
    }
}
