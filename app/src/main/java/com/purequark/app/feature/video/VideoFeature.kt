package com.purequark.app.feature.video

import android.content.Context
import android.util.Log
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.DexResolutionDeferred
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.video.diagnostics.VideoPlaybackDiagnostics
import com.purequark.app.feature.video.guide.VideoLoadingHook
import com.purequark.app.feature.video.options.VideoOptionsHook
import com.purequark.app.feature.video.subtitle.SubtitleFeature
import com.purequark.app.hook.ModuleMain

/** Retry only deferred/failed groups after the unified scan; successful groups remain installed. */
internal class VideoFeature(private val module: ModuleMain, private val loader: ClassLoader) {
    private val installed = mutableSetOf<String>()

    fun install(context: Context) {
        if (context.packageName != ModuleMain.HOST) return
        try {
            val dex = DexLocator.get(context, loader, module)
            val settings = ModuleSettings.fromHost(context).snapshot()
            if (settings.detailedLogging) group("diagnostics") { hooks ->
                dex.batch { VideoPlaybackDiagnostics(hooks).install() }
            }
            val options = VideoOptionsHook()
            if (settings.videoOptions) {
                group("options") { hooks -> dex.batch { options.install(hooks) } }
                group("badges") { hooks -> dex.batch { options.installBadges(hooks) } }
            }
            if (settings.skipVideoGuide) group("guide") { VideoLoadingHook(it).install() }
            if (settings.bilingualSubtitles) {
                group("subtitle") { SubtitleFeature(it, dex).install() }
            }
        } catch (error: Throwable) {
            module.record(Log.ERROR, ModuleMain.TAG, "VIDEO_CONFIG_FAILED type=${error.javaClass.simpleName}")
        }
    }

    fun resolveForScan(diagnostics: Boolean) {
        val hooks = VideoHookGroup(module, loader, "scan", scanOnly = true)
        if (diagnostics) VideoPlaybackDiagnostics(hooks).install()
        else VideoOptionsHook().apply { install(hooks); installBadges(hooks) }
    }

    private fun group(name: String, install: (VideoHookGroup) -> Unit) {
        if (name in installed) return
        val hooks = VideoHookGroup(module, loader, name)
        try {
            install(hooks)
            installed += name
            module.record(Log.INFO, ModuleMain.TAG, "VIDEO_INSTALLED group=$name revision=2")
        } catch (error: Throwable) {
            hooks.rollback()
            if (error is DexResolutionDeferred) {
                DexScanRuntime.awaitTarget(if (name == "badges") "video.options" else "video.$name")
                module.record(Log.INFO, ModuleMain.TAG, "VIDEO_DEFERRED group=$name target=${error.key}")
                return
            }
            module.record(Log.WARN, ModuleMain.TAG, "VIDEO_INSTALL_FAILED group=$name type=${error.javaClass.simpleName}")
        }
    }
}
