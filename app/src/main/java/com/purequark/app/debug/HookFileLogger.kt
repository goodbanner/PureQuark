package com.purequark.app.debug

import java.io.File
import java.io.OutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.RejectedExecutionException
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Serialized bounded I/O. Control operations run behind earlier writes on the same worker. */
internal class HookFileLogger(private val directory: File, private val header: String) {
    private val worker = ThreadPoolExecutor(1, 1, 30L, TimeUnit.SECONDS, ArrayBlockingQueue(200),
        { task -> Thread(task, "PureQuark-LogWriter").apply { isDaemon = true } }, ThreadPoolExecutor.AbortPolicy())
    private val clock = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    val path: String get() = directory.absolutePath

    fun write(priority: Int, message: String) {
        try {
            worker.execute {
                try {
                    directory.mkdirs()
                    val line = "${clock.format(Date())} $priority $message\n"
                    append(File(directory, "purequark.log"), line)
                    if (priority >= 5) append(File(directory, "purequark-error.log"), line)
                    prune()
                } catch (_: Exception) {
                    // Optional file logging must never interrupt the host.
                }
            }
        } catch (_: RejectedExecutionException) {
            // Drop optional detail when the writer queue is full; never block a host callback.
        }
    }
    fun hasLogs(): Boolean = worker.submit<Boolean> { files().any { it.length() > 0 } }.get()
    fun awaitIdle() { worker.submit {}.get() }
    fun export(output: OutputStream) {
        val snapshot = worker.submit<List<Pair<String, ByteArray>>> {
            files().filter { it.length() > 0 }.map { it.name to it.readBytes() }
        }.get()
        check(snapshot.isNotEmpty()) { "No saved logs" }
        ZipOutputStream(output).use { zip ->
            snapshot.forEach { (name, bytes) ->
                zip.putNextEntry(ZipEntry(name)); zip.write(bytes); zip.closeEntry()
            }
        }
    }
    fun clear(): Int = worker.submit<Int> { files().count { !it.delete() } }.get()
    private fun files(): List<File> = directory.listFiles().orEmpty().filter {
        it.isFile && it.name in setOf("purequark.log", "purequark.log.1", "purequark-error.log", "purequark-error.log.1")
    }.sortedBy { it.name }
    private fun append(file: File, line: String) {
        if (file.length() >= 512 * 1024) {
            val previous = File(directory, file.name + ".1")
            check(!previous.exists() || previous.delete())
            check(file.renameTo(previous))
        }
        if (file.length() == 0L) file.appendText(header + "\n", Charsets.UTF_8)
        file.appendText(line.take(32 * 1024).trimEnd('\n') + "\n", Charsets.UTF_8)
    }
    private fun prune() {
        var total = files().sumOf { it.length() }
        for (file in files().sortedBy { it.lastModified() }) {
            if (total <= 2 * 1024 * 1024) break
            val length = file.length()
            if (file.name.endsWith(".1") && file.delete()) total -= length
        }
    }
}
