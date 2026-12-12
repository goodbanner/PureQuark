package com.purequark.app.feature.download

import java.util.concurrent.atomic.AtomicBoolean

/** One chooser decision, one host reply, and one release even when callbacks race. */
internal class DownloadRequest(
    private val forward: () -> Unit,
    private val reply: (Boolean) -> Unit,
    private val release: () -> Unit,
) {
    private val decided = AtomicBoolean()
    private val answered = AtomicBoolean()
    private val released = AtomicBoolean()

    fun forwardNative(): Boolean {
        if (!decided.compareAndSet(false, true)) return false
        try {
            forward()
        } catch (error: Exception) {
            finish(false)
            throw error
        } finally {
            releaseOnce()
        }
        return true
    }

    fun beginExternal(): Boolean = decided.compareAndSet(false, true)

    fun cancel(): Boolean {
        if (!decided.compareAndSet(false, true)) return false
        // A handled cancellation creates no records, just like external submission.
        return finish(true)
    }

    fun finish(success: Boolean): Boolean {
        decided.set(true)
        return nativeReply { reply(success) }
    }

    fun nativeReply(deliver: () -> Unit): Boolean {
        if (!answered.compareAndSet(false, true)) return false
        try { deliver() } finally { releaseOnce() }
        return true
    }

    private fun releaseOnce() {
        if (released.compareAndSet(false, true)) release()
    }
}
