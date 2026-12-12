package com.purequark.app.debug

import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.os.Trace
import com.purequark.app.hook.ModuleMain
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

/** Producer-side timings; optional startup sampling stops after 20 seconds. */
internal object StartupPerformance {
    private val watching = AtomicBoolean()

    fun <T> measure(module: ModuleMain, name: String, action: () -> T): T {
        val start = SystemClock.elapsedRealtimeNanos()
        var success = false
        Trace.beginSection("PureQuark:$name")
        try {
            return action().also { success = true }
        } finally {
            Trace.endSection()
            val elapsed = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000
            module.detail("PERF_STAGE name=$name durationMs=$elapsed success=$success " +
                    "main=${Looper.myLooper() == Looper.getMainLooper()} thread=${Thread.currentThread().name}")
        }
    }

    fun watchStartup(module: ModuleMain) {
        if (!ModuleLog.detailed || !watching.compareAndSet(false, true)) return
        val handler = Handler(Looper.getMainLooper())
        val lastBeat = AtomicLong(SystemClock.uptimeMillis())
        val end = SystemClock.uptimeMillis() + 20_000
        val beat = object : Runnable {
            override fun run() {
                lastBeat.set(SystemClock.uptimeMillis())
                if (ModuleLog.detailed && SystemClock.uptimeMillis() < end) handler.postDelayed(this, 250)
            }
        }
        handler.post(beat)
        Thread({
            try {
                Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
                var reports = 0
                var lastReport = 0L
                while (ModuleLog.detailed && SystemClock.uptimeMillis() < end && reports < 3) {
                    Thread.sleep(250)
                    val now = SystemClock.uptimeMillis()
                    val delay = now - lastBeat.get()
                    if (delay < 750 || now - lastReport < 2_000) continue
                    lastReport = now
                    reports++
                    module.detail("PERF_MAIN_STALL delayMs=$delay sample=$reports")
                    for ((thread, frames) in Thread.getAllStackTraces()) {
                        if (thread !== Looper.getMainLooper().thread &&
                            thread.name != "PureQuark-DexScan" && !thread.name.endsWith(".ui")) continue
                        val stack = frames.take(24).joinToString(" > ")
                        module.detail("PERF_THREAD name=${thread.name} state=${thread.state} stack=$stack")
                    }
                }
            } catch (_: Exception) {
                // Optional sampling never interrupts startup or a host callback.
            } finally {
                handler.removeCallbacks(beat)
            }
        }, "PureQuark-StartupWatch").apply { isDaemon = true }.start()
    }
}
