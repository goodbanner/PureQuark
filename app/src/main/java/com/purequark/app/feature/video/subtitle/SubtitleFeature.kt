package com.purequark.app.feature.video.subtitle

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.purequark.app.compat.DexLocator
import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.feature.video.subtitle.locator.SubtitleLiveTargets
import com.purequark.app.feature.video.subtitle.locator.SubtitlePlayerTargets
import com.purequark.app.feature.video.subtitle.locator.SubtitleRenderTargets
import com.purequark.app.feature.video.subtitle.locator.SubtitleUiTargets
import com.purequark.app.feature.video.subtitle.runtime.SubtitleLiveRenderer
import com.purequark.app.feature.video.subtitle.ui.SubtitlePanelHook
import com.purequark.app.hook.ModuleMain
import java.util.concurrent.Executors

/** Target discovery belongs to the unified queue; installation only consumes cached targets. */
internal class SubtitleFeature(private val hooks: VideoHookGroup, private val dex: DexLocator) {
    fun install() {
        dex.requireSubtitleNative()
        val targets = resolve(dex, hooks.loader)
        val main = Handler(Looper.getMainLooper())
        val worker = Executors.newSingleThreadExecutor { task ->
            Thread(task, "PureQuark-Subtitle").apply { isDaemon = true }
        }
        try {
            val live = SubtitleLiveRenderer(hooks, main)
            live.install(targets.renderer)
            val session = SubtitleSession(hooks, targets.player, live, main, worker)
            session.install()
            SubtitlePanelHook(hooks, targets.ui, session, main).install()
            hooks.module.record(Log.INFO, ModuleMain.TAG,
                "SUBTITLE_UI_INSTALLED revision=4 hostSwitch=true hostAdapter=true hostLevel2=true aot=false lifetime=session timeLimit=none resolution=cache")
        } catch (error: Throwable) {
            worker.shutdown()
            throw error
        }
    }

    class Targets(val player: SubtitlePlayerTargets, val renderer: SubtitleLiveTargets, val ui: SubtitleUiTargets)

    companion object {
        fun resolve(dex: DexLocator, loader: ClassLoader): Targets = dex.batch {
            val player = SubtitlePlayerTargets(dex)
            val renderer = SubtitleLiveTargets(SubtitleRenderTargets(dex, player.option.declaringClass))
            Targets(player, renderer, SubtitleUiTargets(dex, player, loader))
        }
    }
}
