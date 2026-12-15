package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.purequark.app.debug.ModuleLog
import com.purequark.app.debug.browser.BrowserProbeTargets

/** Observe every proven owner after SDK cleanup; never call native destroy directly. */
internal object NativeDisposeWindow {
    private val main = Handler(Looper.getMainLooper())
    fun close(target: BrowserProbeTargets?, probe: NativeLifecycleProbe?, complete: () -> Unit) {
        probe?.destroying()
        val started = SystemClock.uptimeMillis()
        fun log(facts: String) {
            val line = "BROWSER_NATIVE_DISPOSE revision=2 $facts"
            Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
        }
        fun state(): Pair<Boolean?, String> = runCatching { probe?.disposalState() }.getOrNull() ?: (null to "unknown")
        val before = state()
        log("stage=begin allDestroyed=${before.first ?: "unknown"} states=${before.second}")
        try { target?.close { step, success, type -> log("stage=$step success=$success type=$type") } }
        catch (error: Throwable) { log("stage=close_failure type=${(error.cause ?: error).javaClass.simpleName}") }
        if (probe == null) { log("stage=complete observer=unavailable"); complete(); return }
        var samples = 0
        fun sample() {
            val disposal = state()
            val elapsed = SystemClock.uptimeMillis() - started
            log("stage=sample elapsedMs=$elapsed allDestroyed=${disposal.first ?: "unknown"} states=${disposal.second}")
            if (disposal.first == true || ++samples >= 10 || elapsed >= 2500) {
                probe.close()
                log("stage=complete allDestroyed=${disposal.first ?: "unknown"} elapsedMs=$elapsed states=${disposal.second}")
                complete()
            } else main.postDelayed({ sample() }, 250)
        }
        main.postDelayed({ sample() }, 100)
    }
}
