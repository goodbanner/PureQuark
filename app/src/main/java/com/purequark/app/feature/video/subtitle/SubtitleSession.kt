package com.purequark.app.feature.video.subtitle

import android.app.Activity
import android.os.Handler
import android.util.Log
import android.widget.Toast
import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.feature.video.subtitle.locator.SubtitlePlayerTargets
import com.purequark.app.feature.video.subtitle.runtime.SubtitleLiveRenderer
import com.purequark.app.feature.video.subtitle.runtime.SubtitlePacketFixture
import com.purequark.app.feature.video.subtitle.runtime.SubtitlePacketNative
import com.purequark.app.hook.ModuleMain
import java.lang.ref.WeakReference
import java.util.WeakHashMap
import java.util.concurrent.Executor

/** Per-source intent survives native panel destruction; no Activity/controller is retained. */
internal class SubtitleSession(private val hooks: VideoHookGroup, private val targets: SubtitlePlayerTargets,
    private val live: SubtitleLiveRenderer, private val main: Handler, private val worker: Executor) {
    private class Player {
        var generation = 0
        var selected: Int? = null
    }
    private data class Track(val index: Int, val codec: String, val text: Boolean)
    private class Choice(player: Any, val generation: Int, val primary: Int, val secondary: Int) {
        val player = WeakReference(player)
        var request = 0
    }
    private val players = WeakHashMap<Any, Player>()
    private var choice: Choice? = null
    private var modeEnabled = false
    private var secondaryIntent: Int? = null
    private var primaryRequest = 0
    private var internal = false
    var sourceGeneration = 0L
        private set
    var onChanged: () -> Unit = {}
    val enabled: Boolean get() = modeEnabled
    val secondary: Int? get() = choice?.secondary ?: secondaryIntent

    fun install() {
        SubtitlePacketNative.load(hooks.module)
        live.observePlayer = { player -> remember(player) }
        live.onStopped = { reason ->
            if (!internal) {
                choice?.let { it.request++ }
                modeEnabled = false
                snapshot()
                event("STOP", "reason=$reason")
                onChanged()
            }
        }
        hooks.hook(targets.metadata) { chain ->
            val result = chain.proceed()
            chain.thisObject?.let { owner -> main.post { remember(owner) } }
            result
        }
        hooks.hook(targets.prepare) { chain ->
            chain.thisObject?.let { owner -> main.post { remember(owner) } }
            chain.proceed()
        }
        hooks.hook(targets.option) { chain ->
            val owner = chain.thisObject
            val key = chain.getArg(0) as? String
            val value = (chain.getArg(1) as? String)?.toIntOrNull()
            if (owner != null && key == "rw.instance.smooth_switch_video") main.post { invalidate(owner, "source_switch") }
            val result = chain.proceed()
            if (owner != null && key == "rw.instance.select_subtitle") main.post {
                players.getOrPut(owner) { Player() }.selected = value
                if (choice?.player?.get() === owner && choice?.primary != value) stop("primary_changed")
            }
            result
        }
        targets.seeks.forEach { method -> hooks.hook(method) { chain ->
            val owner = chain.thisObject
            val position = (chain.getArg(0) as? Number)?.toLong()
            if (owner != null && position != null) onMain { live.seek(owner, position) }
            chain.proceed()
        } }
        targets.lifecycle.forEach { method -> hooks.hook(method) { chain ->
            chain.thisObject?.let { owner -> onMain { invalidate(owner, method.name) } }
            chain.proceed()
        } }
    }

    fun bind(primary: Int?, trackIndexes: Set<Int>) {
        if (secondaryIntent != null && secondaryIntent !in trackIndexes) secondaryIntent = null
        val current = choice ?: return
        if (current.player.get() == null || current.primary != primary ||
            current.secondary !in trackIndexes) stop("panel_source_changed")
    }
    fun beginMode() { modeEnabled = true; onChanged() }
    fun chooseSecondary(index: Int) { secondaryIntent = index }
    fun supports(index: Int, asSecondary: Boolean): Boolean {
        val available = players.keys.toList().filter {
            runCatching { (targets.duration.invoke(it) as Int) > 0 }.getOrDefault(false)
        }
        val candidates = available.filter { runCatching { targets.playing.invoke(it) == true }.getOrDefault(false) }.ifEmpty { available }
        val player = candidates.singleOrNull() ?: return false
        return runCatching { tracks(player).singleOrNull { it.index == index }?.let {
            it.text && (!asSecondary || it.codec in setOf("subrip", "mov_text"))
        } == true }.getOrDefault(false)
    }
    fun defaultSecondary(primary: Int?, indexes: Set<Int>): Int? = players.keys.toList().asSequence()
        .filter { runCatching { (targets.duration.invoke(it) as Int) > 0 }.getOrDefault(false) }
        .mapNotNull { runCatching { tracks(it) }.getOrNull() }.flatten()
        .firstOrNull { it.index in indexes && it.index != primary && it.text && it.codec in setOf("subrip", "mov_text") }?.index

    fun changePrimary(activity: Activity, first: Int, second: Int, select: () -> Unit) {
        stop("primary_requested")
        beginMode()
        val request = ++primaryRequest
        val expectedSource = sourceGeneration
        val owner = WeakReference(activity)
        val started = android.os.SystemClock.elapsedRealtime()
        select()
        main.post(object : Runnable {
            override fun run() {
                if (request != primaryRequest || expectedSource != sourceGeneration) return
                val host = owner.get() ?: return
                if (host.isFinishing || host.isDestroyed) return
                val confirmed = players.entries.filter { (player, state) ->
                    state.selected == first && runCatching { (targets.duration.invoke(player) as Int) > 0 }.getOrDefault(false)
                }
                if (confirmed.size == 1) enable(host, first, second) { }
                else if (android.os.SystemClock.elapsedRealtime() - started < 3_000) main.postDelayed(this, 50)
                else { stop("primary_timeout"); event("PRIMARY_TIMEOUT", "target=$first"); Toast.makeText(host, "主字幕切换尚未确认，请重新开启双语字幕", Toast.LENGTH_LONG).show() }
            }
        })
    }

    fun enable(activity: Activity, primary: Int?, second: Int?, complete: (Boolean) -> Unit) {
        stop("replace", notify = false)
        val available = players.keys.toList().filter {
            runCatching { (targets.duration.invoke(it) as Int) > 0 }.getOrDefault(false)
        }
        val candidates = available.filter { runCatching { targets.playing.invoke(it) == true }.getOrDefault(false) }.ifEmpty { available }
        val player = candidates.singleOrNull()
        if (player == null || primary == null || second == null || primary == second) {
            fail(activity, "请选择不同的主字幕和副字幕，并保持唯一视频正在播放", complete); return
        }
        val state = players.getValue(player)
        val media = runCatching { tracks(player) }.getOrElse {
            fail(activity, "无法读取当前字幕轨道，已保留原生字幕", complete); return
        }
        if (media.size < 2) { fail(activity, "当前视频至少需要两条内嵌字幕", complete); return }
        if (media.singleOrNull { it.index == primary }?.text != true ||
            media.singleOrNull { it.index == second }?.let { it.text && it.codec in setOf("subrip", "mov_text") } != true) {
            fail(activity, "当前原型的副字幕支持 SubRip 和 mov_text，主字幕需要文字轨道", complete); return
        }
        val source = runCatching { targets.source(player) }.getOrElse {
            fail(activity, "无法确认当前播放源，已保留原生字幕", complete); return
        }
        val current = Choice(player, state.generation, primary, second)
        secondaryIntent = second
        modeEnabled = true
        choice = current
        val request = ++current.request
        val owner = WeakReference(activity)
        val context = activity.applicationContext
        onChanged()
        worker.execute {
            val prepared = runCatching { SubtitlePacketNative.prepare(SubtitlePacketFixture.create(context).absolutePath) }
                .getOrElse { "state=failed reason=prepare_exception" }
            main.post {
                if (choice !== current || request != current.request) return@post
                val host = owner.get()
                if (host == null || host.isDestroyed || host.isFinishing) { stop("owner_gone"); return@post }
                val unchanged = runCatching {
                    state.generation == current.generation && targets.source(player).url == source.url &&
                        tracks(player) == media && (targets.duration.invoke(player) as Int) > 0 &&
                        (state.selected == null || state.selected == primary)
                }.getOrDefault(false)
                val armed = if (prepared.startsWith("state=ready") && unchanged) runCatching {
                    SubtitlePacketNative.arm(source.url, media.map { it.index }.toIntArray(),
                        media.map { it.codec }.toTypedArray(), primary, second)
                }.getOrDefault("state=failed") else "state=failed"
                if (!armed.startsWith("state=armed")) {
                    stop("start_failed")
                    fail(host, "双语字幕启动失败，请导出 SUBTITLE_UI 日志", complete)
                    event("START_FAILED", "prepared=${prepared.startsWith("state=ready")} sourceCurrent=$unchanged")
                    return@post
                }
                runCatching {
                    live.start(host, player) { targets.position.invoke(player) as Int }
                }.onFailure {
                    stop("renderer_start_failed")
                    fail(host, "原生字幕渲染绑定失败", complete)
                    return@post
                }
                event("START", "primary=$primary secondary=$second prototypeDeadlineMs=120000")
                main.postDelayed({ if (choice === current) stop("prototype_timeout") }, 120_000)
                complete(true)
                onChanged()
            }
        }
    }

    fun stop(reason: String, notify: Boolean = true) {
        val running = choice != null
        primaryRequest++
        modeEnabled = false
        choice?.let { it.request++ }
        choice = null
        internal = true
        try { live.stop(reason); if (running) snapshot() }
        finally { internal = false }
        if (notify) onChanged()
    }
    private fun invalidate(player: Any, reason: String) {
        sourceGeneration++
        secondaryIntent = null
        if (choice?.player?.get() === player) stop(reason)
        players[player]?.let { it.generation++; it.selected = null }
        if (reason == "release") players.remove(player)
    }
    private fun tracks(player: Any): List<Track> {
        val metadata = checkNotNull(targets.metadata.invoke(player))
        val values = metadata.javaClass.getField("trackList").get(metadata) as List<*>
        return values.filterNotNull().mapNotNull { value ->
            fun field(name: String) = value.javaClass.getField(name).get(value)
            if (field("type") != 3 || field("isPlugin") == true) null
            else Track(field("index") as Int, field("codecName") as String, field("subType") == 1)
        }.also { list -> require(list.zipWithNext().all { (a, b) -> a.index < b.index }) }
    }
    private fun onMain(action: () -> Unit) { if (android.os.Looper.myLooper() == main.looper) action() else main.post(action) }
    private fun remember(player: Any) { if (!players.containsKey(player)) players[player] = Player() }
    private fun snapshot() {
        runCatching { SubtitlePacketNative.snapshot(true) }.fold({ value ->
            value.lineSequence().forEachIndexed { index, line ->
                hooks.module.detail("SUBTITLE_PACKET_${if (index == 0) "SUMMARY" else "DECODE_SUMMARY"} $line")
            }
        }, { event("STOP_FAILED", "type=${it.javaClass.simpleName}") })
    }
    private fun fail(activity: Activity, message: String, complete: (Boolean) -> Unit) {
        Toast.makeText(activity, message, Toast.LENGTH_LONG).show(); complete(false)
    }
    private fun event(name: String, value: String) = hooks.module.record(Log.INFO, ModuleMain.TAG, "SUBTITLE_UI_$name $value")
}
