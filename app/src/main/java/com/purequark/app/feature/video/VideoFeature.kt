package com.purequark.app.feature.video

import android.content.Context
import android.util.Log
import com.purequark.app.compat.DexLocator
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.video.diagnostics.VideoPlaybackDiagnostics
import com.purequark.app.feature.video.guide.VideoLoadingHook
import com.purequark.app.feature.video.options.VideoOptionsHook
import com.purequark.app.feature.video.subtitle.SubtitleFeature
import com.purequark.app.hook.ModuleMain

/** Video startup orchestration; UI and decoder work resolve on the subtitle worker. */
internal class VideoFeature(private val module: ModuleMain, private val loader: ClassLoader) {
    private var configured = false

    fun install(context: Context) {
        if (configured || context.packageName != ModuleMain.HOST) return
        configured = true
        try {
            val dex = DexLocator.get(context, loader, module)
            val settings = ModuleSettings.fromHost(context).snapshot()
            if (settings.detailedLogging) group("diagnostics") { hooks ->
                dex.batch { VideoPlaybackDiagnostics(hooks).install() }
            }
            val options = VideoOptionsHook()
            if (settings.videoOptions) group("options") { hooks ->
                dex.batch { options.install(hooks); group("badges", options::installBadges) }
            }
            if (settings.skipVideoGuide) group("guide") { VideoLoadingHook(it).install() }
            // Prototype is manually enabled by its own switch; logging is optional.
            group("subtitle") { SubtitleFeature(it, dex).install() }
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
        val hooks = VideoHookGroup(module, loader, name)
        try {
            install(hooks)
            module.record(Log.INFO, ModuleMain.TAG, "VIDEO_INSTALLED group=$name revision=2")
        } catch (error: Throwable) {
            hooks.rollback()
            module.record(Log.WARN, ModuleMain.TAG, "VIDEO_INSTALL_FAILED group=$name type=${error.javaClass.simpleName}")
        }
    }
}
