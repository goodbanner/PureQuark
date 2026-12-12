package com.purequark.app.feature.video.subtitle.runtime

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.SpannableStringBuilder
import android.text.SpannedString
import android.view.View
import com.purequark.app.feature.video.subtitle.locator.SubtitleLiveTargets
import com.purequark.app.feature.video.VideoHookGroup
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Render through the SAME host helper/view. Never sets host appearance or visibility. */
internal class SubtitleLiveRenderer(private val hooks: VideoHookGroup, private val main: Handler) {
    private class Session(activity: Activity, player: Any, val position: () -> Int, epoch: Long) {
        val activity = WeakReference(activity)
        val player = WeakReference(player)
        val timeline = SubtitleLiveBuffer()
        val recovery = SubtitleSeekRecovery(epoch)
        var helper: WeakReference<Any>? = null
        var primary: CharSequence = ""
        var primaryStart = 0L
        var primaryEnd = 0L
        var last: CharSequence = ""
        var frames = 0
        var both = 0
        var empty = 0
        var stale = 0
        val started = SystemClock.elapsedRealtime()
        var waitLogged = false
        var lastSample = 0L
        var lastPosition = -1L
    }
    private class Delivery(val session: Session, val epoch: Long)
    private lateinit var targets: SubtitleLiveTargets
    private val listeners = WeakHashMap<Any, WeakReference<Any>>()
    private val pending = WeakHashMap<Any, Delivery>()
    private val listenerMethods = mutableSetOf<Method>()
    @Volatile private var session: Session? = null
    var onStopped: (String) -> Unit = {}
    private var internal = false
    var observePlayer: (Any) -> Unit = {}
    private val tick = object : Runnable {
        override fun run() {
            val current = session ?: return
            try {
                val activity = current.activity.get()
                if (activity == null || activity.isFinishing || activity.isDestroyed || current.player.get() == null) {
                    stop("owner_unavailable"); return
                }
                val position = current.position().toLong() * 1000
                if (position < 0) { stop("invalid_position"); return }
                var epoch = SubtitlePacketNative.epoch()
                if (epoch != current.recovery.epoch) resetForSeek(current, epoch, null)
                if (!current.recovery.waiting && current.lastPosition >= 0 &&
                    (position < current.lastPosition - 500_000 || position > current.lastPosition + 2_000_000)) {
                    epoch = SubtitlePacketNative.requestSeek()
                    if (epoch <= 0) { stop("position_recovery_unavailable"); return }
                    resetForSeek(current, epoch, position)
                }
                current.lastPosition = position
                val payload = SubtitlePacketNative.drain()
                val afterDrain = SubtitlePacketNative.epoch()
                if (afterDrain != current.recovery.epoch) resetForSeek(current, afterDrain, null)
                // The player clock may still report the OLD position while native
                // packets already belong to a backward seek. Do not expire them yet.
                val state = current.timeline.accept(payload, if (current.recovery.waiting) 0 else position, afterDrain)
                if (state > 0 && state != 11) { stop("native_$state"); return }
                if (state == 11 && !current.recovery.waiting) resetForSeek(current, afterDrain, null)
                val now = SystemClock.elapsedRealtime()
                if (current.recovery.timedOut(now)) { stop("seek_recovery_timeout"); return }
                if (current.recovery.ready(position, now) && SubtitlePacketNative.resumeSeek(current.recovery.epoch)) {
                    current.recovery.resumed()
                    event("SEEK_RESUMED", "epoch=${current.recovery.epoch} positionMs=${position / 1000} lifetime=session")
                }
                if (current.helper == null && !current.waitLogged && SystemClock.elapsedRealtime() - current.started > 10_000) {
                    event("WAITING", "reason=host_primary_callback_required"); current.waitLogged = true
                }
                refresh(current, position)
                if (now - current.lastSample >= 5_000) {
                    event("SAMPLE", "positionMs=${position / 1000} epoch=${current.recovery.epoch} seeking=${current.recovery.waiting} bound=${current.helper?.get() != null} received=${current.timeline.received} late=${current.timeline.late} frames=${current.frames} both=${current.both} empty=${current.empty}")
                    current.lastSample = now
                }
                main.postDelayed(this, 50)
            } catch (error: Throwable) {
                event("FAILED", "type=${error.javaClass.simpleName}"); stop("preview_exception")
            }
        }
    }

    fun install(targets: SubtitleLiveTargets) {
        this.targets = targets
        hooks.hook(targets.callback.execute) { chain ->
            val current = session
            val player = chain.getArg(0)
            if (player != null) main.post { observePlayer(player) }
            if (current != null && player === current.player.get()) runCatching {
                targets.listener.get(chain.thisObject)?.let { listener ->
                    synchronized(listeners) { listeners[listener] = WeakReference(player) }
                    installListener(targets.delivery(listener))
                }
            }.onFailure { event("BIND_FAILED", "type=${it.javaClass.simpleName}") }
            chain.proceed()
        }
        hooks.hook(targets.callback.render) { chain ->
            val current = session
            val subtitle = chain.getArg(0)
            val delivery = if (onMain()) synchronized(pending) { pending.remove(subtitle) } else null
            if (current != null && delivery?.session === current && subtitle != null && onMain()) {
                var rejected = false
                runCatching {
                    val epoch = SubtitlePacketNative.epoch()
                    if (epoch != current.recovery.epoch) resetForSeek(current, epoch, null)
                    if (delivery.epoch != epoch) {
                        if (current.stale++ < 6) event("STALE", "stage=queued_callback epoch=${delivery.epoch} current=$epoch")
                        rejected = true
                        return@runCatching
                    }
                    if (targets.continuous.invoke(subtitle) == true ||
                        java.lang.reflect.Array.getLength(targets.bitmaps.invoke(subtitle) ?: emptyArray<Any>()) > 0) {
                        stop("non_text_primary"); return@runCatching
                    }
                    val helper = chain.thisObject ?: return@runCatching
                    val view = targets.view.invoke(helper) as View
                    if (!view.isAttachedToWindow || view.rootView !== current.activity.get()?.window?.decorView) return@runCatching
                    val previous = current.helper?.get()
                    if (previous != null && previous !== helper) { stop("renderer_ambiguous"); return@runCatching }
                    val primaryStart = targets.start.invoke(subtitle) as Long
                    val primaryEnd = targets.end.invoke(subtitle) as Long
                    val primaryText = targets.subtitleText.invoke(subtitle) as? String ?: ""
                    val positionUs = current.position().toLong() * 1000
                    if ((primaryText.isNotEmpty() && primaryEnd > primaryStart &&
                                (positionUs < primaryStart - 2_000_000 || positionUs > primaryEnd + 2_000_000)) ||
                        (primaryText.isEmpty() && kotlin.math.abs(positionUs - primaryStart) > 2_000_000)) {
                        rejected = true
                        if (current.stale++ < 6) event("STALE", "stage=timestamp positionMs=${positionUs / 1000} epoch=$epoch")
                        return@runCatching
                    }
                    if (previous == null) event("BOUND", "renderer=host_existing_helper style=host_unchanged view=host_existing_view")
                    current.helper = WeakReference(helper)
                    current.primary = primaryText
                    current.primaryStart = primaryStart
                    current.primaryEnd = primaryEnd
                    if (current.frames < 6) event("PRIMARY", "positionMs=${current.position()} startUs=${current.primaryStart} endUs=${current.primaryEnd} chars=${current.primary.length}")
                }.onFailure { event("FAILED", "type=${it.javaClass.simpleName}"); stop("bind_exception") }
                if (rejected || current.recovery.waiting) return@hook null
            }
            val result = chain.proceed()
            if (session === current && current != null && onMain()) runCatching { refresh(current) }
                .onFailure { stop("render_exception") }
            result
        }
        hooks.hook(targets.text) { chain ->
            val current = session
            if (internal || !onMain() || current == null || current.helper?.get() !== chain.thisObject) chain.proceed()
            else {
                val epoch = SubtitlePacketNative.epoch()
                if (epoch != current.recovery.epoch) resetForSeek(current, epoch, null)
                val primary = chain.getArg(0) as? CharSequence ?: ""
                if (!current.recovery.waiting) current.primary = primary as? String ?: SpannedString(primary)
                val joined = runCatching { combined(current, current.position().toLong() * 1000) }
                    .getOrElse { stop("combine_exception"); primary }
                recordRender(current, joined, current.position().toLong() * 1000)
                chain.proceed(chain.args.toTypedArray().also { it[0] = joined })
            }
        }
        hooks.hook(targets.stop) { chain ->
            if (onMain() && session?.helper?.get() === chain.thisObject) stop("host_helper_stopped")
            chain.proceed()
        }
        event("INSTALLED", "revision=2 seekRecovery=epoch style=shared_host_helper clock=apollo intervalMs=50 content=redacted")
    }
    @Synchronized private fun installListener(method: Method) {
        if (!listenerMethods.add(method)) return
        hooks.hook(method) { chain ->
            val player = synchronized(listeners) { listeners[chain.thisObject]?.get() }
            val subtitle = chain.getArg(0)
            val current = session
            if (current != null && player === current.player.get() && subtitle != null) synchronized(pending) {
                if (pending.size >= 32) pending.clear()
                pending[subtitle] = Delivery(current, SubtitlePacketNative.epoch())
            }
            chain.proceed()
        }
    }
    fun start(activity: Activity, player: Any, position: () -> Int) {
        check(::targets.isInitialized)
        // Caller stops the previous session before arming a new native decoder.
        check(session == null) { "previous_renderer_session_active" }
        SubtitlePacketNative.previewOutput(true)
        session = Session(activity, player, position, SubtitlePacketNative.epoch()).apply { lastSample = SystemClock.elapsedRealtime() }
        event("START", "lifetime=session timeLimit=none primary=host secondary=native_shared_reader appearance=host")
        main.post(tick)
    }
    fun seek(player: Any, positionMs: Long) {
        val current = session?.takeIf { it.player.get() === player } ?: return
        val epoch = SubtitlePacketNative.requestSeek()
        if (epoch <= 0) { stop("seek_recovery_unavailable"); return }
        resetForSeek(current, epoch, positionMs * 1000)
    }
    private fun resetForSeek(current: Session, epoch: Long, targetUs: Long?) {
        current.recovery.begin(epoch, targetUs, SystemClock.elapsedRealtime())
        current.timeline.reset(epoch)
        current.primary = ""; current.primaryStart = 0; current.primaryEnd = 0
        current.lastPosition = -1
        current.last = ""
        current.helper?.get()?.let { helper ->
            internal = true
            try { targets.text.invoke(helper, "") } finally { internal = false }
        }
        event("SEEK_WAIT", "epoch=$epoch targetMs=${targetUs?.div(1000) ?: "native"} buffers=cleared secondTrack=preserved")
    }
    fun stop(reason: String) {
        val current = session ?: return
        session = null
        main.removeCallbacks(tick)
        runCatching { SubtitlePacketNative.previewOutput(false) }
            .getOrElse { event("OUTPUT_STOP_FAILED", "type=${it.javaClass.simpleName}") }
        val helper = current.helper?.get()
        val restored = helper != null && onMain() && runCatching {
            internal = true
            try { targets.text.invoke(helper, primaryAt(current, current.position().toLong() * 1000)) }
            finally { internal = false }
        }.isSuccess
        synchronized(listeners) { listeners.clear() }
        synchronized(pending) { pending.clear() }
        event("STOP", "reason=$reason received=${current.timeline.received} frames=${current.frames} both=${current.both} empty=${current.empty} stale=${current.stale} restoredPrimary=$restored")
        onStopped(reason)
    }
    private fun primaryAt(current: Session, time: Long): CharSequence =
        if (current.recovery.waiting || (current.primaryEnd > current.primaryStart && time !in current.primaryStart until current.primaryEnd)) "" else current.primary
    private fun combined(current: Session, time: Long): CharSequence {
        if (current.recovery.waiting) return ""
        val primary = primaryAt(current, time)
        val second = current.timeline.at(time)
        return if (second.isEmpty()) primary else if (primary.isEmpty()) second
        else SpannableStringBuilder(primary).append('\n').append(second)
    }
    private fun refresh(current: Session, time: Long = current.position().toLong() * 1000) {
        val helper = current.helper?.get() ?: return
        val view = targets.view.invoke(helper) as? View
        if (view == null || !view.isAttachedToWindow) { stop("host_view_detached"); return }
        val text = combined(current, time)
        if (text.toString() == current.last.toString()) return
        recordRender(current, text, time)
        internal = true
        try { targets.text.invoke(helper, text) } finally { internal = false }
    }
    private fun recordRender(current: Session, text: CharSequence, time: Long) {
        if (text.toString() == current.last.toString()) return
        current.last = text; current.frames++
        if (primaryAt(current, time).isNotEmpty() && current.timeline.at(time).isNotEmpty()) current.both++
        if (text.isEmpty()) current.empty++
        if (current.frames <= 6) event("RENDER", "positionMs=${time / 1000} chars=${text.length} empty=${text.isEmpty()}")
    }
    private fun onMain() = Looper.myLooper() == main.looper
    private fun event(name: String, value: String) = hooks.module.detail("SUBTITLE_LIVE_$name $value")
}
