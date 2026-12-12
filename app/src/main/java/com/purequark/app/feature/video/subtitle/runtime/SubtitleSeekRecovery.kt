package com.purequark.app.feature.video.subtitle.runtime

import kotlin.math.abs

/** Main-thread seek state; repeated seeks keep the original preview lifetime. */
internal class SubtitleSeekRecovery(var epoch: Long) {
    var waiting = false
        private set
    private var targetUs: Long? = null
    private var requestedAt = 0L
    private var stableAt = 0L
    private var previousUs = -1L

    fun begin(epoch: Long, targetUs: Long?, nowMs: Long) {
        this.epoch = epoch
        if (!waiting || targetUs != null) this.targetUs = targetUs
        waiting = true
        requestedAt = nowMs
        stableAt = nowMs
        previousUs = -1
    }

    fun ready(positionUs: Long, nowMs: Long): Boolean {
        if (!waiting) return false
        if (previousUs >= 0 && abs(positionUs - previousUs) > 1_000_000) stableAt = nowMs
        previousUs = positionUs
        return positionUs >= 0 && nowMs - requestedAt >= 250 && nowMs - stableAt >= 150 &&
            (targetUs?.let { abs(positionUs - it) <= 3_000_000 } != false)
    }

    fun resumed() { waiting = false; targetUs = null }
    fun timedOut(nowMs: Long): Boolean = waiting && nowMs - requestedAt >= 15_000
}
