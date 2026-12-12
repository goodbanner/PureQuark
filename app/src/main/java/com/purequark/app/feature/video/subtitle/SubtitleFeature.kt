package com.purequark.app.feature.video.subtitle

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.feature.video.subtitle.locator.SubtitlePlayerTargets
import com.purequark.app.feature.video.subtitle.locator.SubtitleRenderTargets
import com.purequark.app.feature.video.subtitle.locator.SubtitleLiveTargets
import com.purequark.app.feature.video.subtitle.locator.SubtitleUiTargets
import com.purequark.app.feature.video.subtitle.runtime.SubtitleLiveRenderer
import com.purequark.app.feature.video.subtitle.ui.SubtitlePanelHook
import com.purequark.app.hook.FlutterInitializationHook
import com.purequark.app.hook.ModuleMain
import java.util.concurrent.Executors

/** Resolve off-main after startup; failures roll back only this subtitle group. */
internal class SubtitleFeature(private val hooks: VideoHookGroup, private val dex: DexLocator) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "PureQuark-Subtitle").apply { isDaemon = true }
    }

    fun install() {
        val requested = SystemClock.elapsedRealtime()
        hooks.module.record(Log.INFO, ModuleMain.TAG, "SUBTITLE_UI_SCHEDULED revision=2 delayMs=12000")
        val deferred = object : Runnable {
            private var waiting = false
            override fun run() {
                if (FlutterInitializationHook.preparing || DexScanRuntime.running) {
                    if (!waiting) hooks.module.record(Log.INFO, ModuleMain.TAG,
                        "SUBTITLE_UI_WAITING reason=startup_work elapsedMs=${SystemClock.elapsedRealtime() - requested}")
                    waiting = true
                    main.postDelayed(this, 1_000)
                    return
                }
                worker.execute {
                    var stage = "player_targets"
                    try {
                        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
                        hooks.module.record(Log.INFO, ModuleMain.TAG, "SUBTITLE_UI_RESOLVE_BEGIN revision=2")
                        val targets = dex.batch { SubtitlePlayerTargets(dex) }
                        stage = "renderer_targets"
                        val renderer = dex.batch {
                            SubtitleLiveTargets(SubtitleRenderTargets(dex, targets.option.declaringClass))
                        }
                        stage = "ui_targets"
                        val ui = dex.batch { SubtitleUiTargets(dex, targets, hooks.loader) }
                        stage = "install_runtime"
                        val live = SubtitleLiveRenderer(hooks, main)
                        live.install(renderer)
                        val session = SubtitleSession(hooks, targets, live, main, worker)
                        session.install()
                        stage = "install_panel"
                        SubtitlePanelHook(hooks, ui, session, main).install()
                        hooks.module.record(Log.INFO, ModuleMain.TAG,
                            "SUBTITLE_UI_INSTALLED revision=2 hostSwitch=true hostAdapter=true hostLevel2=true aot=false prototypeDeadlineMs=120000 elapsedMs=${SystemClock.elapsedRealtime() - requested}")
                    } catch (error: Throwable) {
                        hooks.rollback()
                        val site = error.stackTrace.take(8).joinToString(">") { frame ->
                            "${frame.className}.${frame.methodName}:${frame.lineNumber}"
                        }
                        hooks.module.record(Log.WARN, ModuleMain.TAG,
                            "SUBTITLE_UI_INSTALL_FAILED revision=2 stage=$stage type=${error.javaClass.simpleName} site=$site")
                    }
                }
            }
        }
        main.postDelayed(deferred, 12_000)
    }
}
