package com.purequark.app.feature.extension.update

import android.os.Handler
import android.os.Looper
import com.purequark.app.feature.extension.data.ExtensionRepository

/** Lives with the browser process, not an Android background service. Deadlines survive process restarts. */
internal class ExtensionUpdateScheduler(repository: ExtensionRepository, private val updates: ExtensionUpdateCoordinator) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private var started = false
    private var closed = false
    private val tick = object : Runnable {
        override fun run() {
            if (closed) return
            updates.checkAll()
            main.postDelayed(this, 10 * 60_000L)
        }
    }
    private val subscription = repository.observe { state ->
        if (!state.loading && !started) { started = true; main.postDelayed(tick, 10_000) }
    }
    override fun close() { closed = true; main.removeCallbacks(tick); subscription.close(); updates.close() }
}
