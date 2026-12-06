package com.purequark.app.feature.video

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import com.purequark.app.config.ModuleSettings
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/** Quark 10.22.5.1200 only. Server responses and request rights are never rewritten. */
internal class VideoOptionsHook(
    private val module: ModuleMain,
    private val loader: ClassLoader,
) {
    private var configured = false
    private val qualityPanel = ThreadLocal<Boolean>()
    private val qualityCheck = ThreadLocal<Boolean>()
    private val audioPanel = ThreadLocal<Boolean>()
    private val audioCheck = ThreadLocal<Boolean>()

    fun install() {
        val hooks = VideoHookGroup(module, loader, "config")
        @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        hooks.hook(attach) { chain ->
            val context = chain.getArg(0) as? Context
            if (context?.packageName == ModuleMain.HOST && !configured) {
                configured = true
                configure(context)
            }
            chain.proceed()
        }
    }

    @Suppress("DEPRECATION")
    private fun configure(context: Context) {
        try {
            if (context.packageManager.getPackageInfo(ModuleMain.HOST, 0).versionName != "10.22.5.1200") {
                module.log(Log.WARN, ModuleMain.TAG, "VIDEO_UNSUPPORTED; player unchanged")
                return
            }
            val config = ModuleSettings.fromHost(context).snapshot()
            if (config.videoDiagnostics) {
                installGroup("diagnostics") { VideoPlaybackDiagnostics(it).install() }
            }
            if (config.videoOptions) {
                installGroup("options") {
                    installOptions(it)
                    installGroup("badges", ::installBadges)
                }
            }
            if (config.skipVideoGuide) {
                installGroup("guide") { VideoLoadingHook(it).install() }
            }
        } catch (error: Exception) {
            module.log(Log.ERROR, ModuleMain.TAG, "VIDEO_CONFIG_FAILED type=${error.javaClass.simpleName}")
        }
    }

    private fun installGroup(name: String, install: (VideoHookGroup) -> Unit) {
        val hooks = VideoHookGroup(module, loader, name)
        try {
            install(hooks)
            module.log(Log.INFO, ModuleMain.TAG, "VIDEO_INSTALLED group=$name revision=1")
        } catch (error: Throwable) {
            hooks.rollback()
            module.log(Log.ERROR, ModuleMain.TAG,
                "VIDEO_INSTALL_FAILED group=$name type=${error.javaClass.simpleName}")
        }
    }

    private fun installOptions(hooks: VideoHookGroup) {
        val resolution = "$VIDEO.model.Resolution"
        val store = "com.quark.kmp.base.kmp_base.mvi.Store"
        val continuation = "kotlin.coroutines.e"
        val audio = "$VIDEO.model.AudioEffect"
        val bool = "boolean"

        // Each coroutine invocation gets its own scope, including re-entry on resume.
        // Never keep a ThreadLocal set while a coroutine is suspended.
        scoped(hooks, qualityPanel, hooks.method(
            $$"$$PANEL$b", "b", resolution, bool))
        scoped(hooks, qualityCheck, hooks.method(
            "$VIDEO.redux.middleware.ItemSwitchResolutionMiddlewareAction",
            "h", resolution, store, continuation))
        scoped(hooks, audioPanel, hooks.method(PANEL, "z", audio))
        scoped(hooks, audioCheck, hooks.method(
            "$VIDEO.redux.middleware.ItemSwitchAudioMiddlewareAction",
            "c", audio, "java.lang.String", store, continuation))

        for (name in listOf("z", "u")) {
            val method = hooks.method("com.ucpro.feature.clouddrive.member.MemberModel", name)
            check(method.returnType == Boolean::class.javaPrimitiveType)
            hooks.hook(method) { chain ->
                if (qualityPanel.get() == true) true else chain.proceed()
            }
        }
        for (name in listOf("q", "u", "y")) {
            val method = hooks.method("$VIDEO.f", name)
            check(method.returnType == Boolean::class.javaPrimitiveType)
            hooks.hook(method) { chain ->
                if (qualityCheck.get() == true || audioCheck.get() == true) true
                else chain.proceed()
            }
        }
        hooks.hook(hooks.method(resolution, "getAccessAble")) { chain ->
            if (qualityCheck.get() == true) true else chain.proceed()
        }
        // Use the normal switch action instead of a local timed trial launcher.
        // Keep right/use_right, available streams and server trial permissions intact.
        hooks.hook(hooks.method("mw2.b", "c", store, resolution)) { chain ->
            if (qualityPanel.get() == true) null else chain.proceed()
        }
        hooks.hook(hooks.method("$VIDEO.model.AudioInfoKt", "isAudioEnhanceTrialTarget", audio)) { chain ->
            if (audioPanel.get() == true) false else chain.proceed()
        }

        // This provider belongs exclusively to the native filter controller.
        // Its decoder/prepared/Dolby/AI compatibility checks still run normally.
        val filterMember = hooks.method(FILTER, "B")
        check(filterMember.returnType == Boolean::class.javaPrimitiveType)
        hooks.hook(filterMember) { true }
    }

    private fun installBadges(hooks: VideoHookGroup) {
        val optionBadge = ThreadLocal<Boolean>()
        val resolutionAdapter = "com.ucpro.feature.player.ui.view.resolution.IntelligentCinemaResolutionAdapter"
        val audioAdapter = "com.ucpro.feature.player.ui.view.resolution.IntelligentCinemaAudioAdapter"
        scoped(hooks, optionBadge, hooks.method(
            $$"$$resolutionAdapter$IntelligentCinemaContentItemView", "b",
            "$VIDEO.model.Resolution", "boolean"))
        scoped(hooks, optionBadge, hooks.method(
            $$"$$audioAdapter$IntelligentCinemaAudioContentItemView", "b",
            $$"$$audioAdapter$a", "boolean", "boolean", "boolean"))

        // Replace only the badge artwork requested while binding these cards.
        // Keep trial badges, selection icons and all playback rights unchanged.
        val vipBadges = setOf(
            "cloud_video_label_svip.png",
            "intelligent_cinema_video_panel_item_intelligent_cinema_corner_ssvip.png",
            "intelligent_cinema_video_panel_item_intelligent_cinema_corner_ssvip_select.png",
        )
        hooks.hook(hooks.method("com.ucpro.ui.resource.b", "S", "java.lang.String")) { chain ->
            val name = chain.getArg(0) as? String
            if (optionBadge.get() == true && name in vipBadges) {
                val args = chain.args.toTypedArray()
                args[0] = "cloud_video_label_free_limit.png"
                chain.proceed(args)
            } else chain.proceed()
        }

        val filterBadge = ThreadLocal<Boolean>()
        val filterUi = "com.ucpro.feature.player.ui.stylefilter"
        scoped(hooks, filterBadge, hooks.method(
            "$filterUi.StyleFilterCardView", "a", "$filterUi.e", "boolean", "int"))
        val displayRight = hooks.method("$filterUi.e", "d")
        check(displayRight.returnType == Int::class.javaPrimitiveType)
        hooks.hook(displayRight) { chain ->
            val original = chain.proceed()
            // This immutable panel DTO is read only during card binding here.
            // The host renders its own light/dark free badge and accessibility text.
            // Do not mutate the DTO or the separate playback/filter permission model.
            if (filterBadge.get() == true && original == 2) 1 else original
        }
    }

    private fun scoped(hooks: VideoHookGroup, scope: ThreadLocal<Boolean>, method: Method) {
        hooks.hook(method) { chain ->
            val previous = scope.get()
            scope.set(true)
            try {
                chain.proceed()
            } finally {
                if (previous == null) scope.remove() else scope.set(previous)
            }
        }
    }

    internal companion object {
        const val VIDEO = "com.quark.kmp.kmp_clouddrive.video"
        const val PANEL = "com.ucpro.feature.player.panel.ExtendPanelHelper"
        const val FILTER = "com.ucpro.feature.player.clouddrvie.stylefilter.k"
        const val LAYOUT = $$"com.ucpro.feature.player.clouddrvie.CDMediaPlayer$MediaPlayerItemLayout"
    }
}

/** One independently reversible installation group; no global reflection hooks. */
internal class VideoHookGroup(
    val module: ModuleMain,
    val loader: ClassLoader,
    private val name: String,
) {
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun type(name: String): Class<*> = when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        else -> Class.forName(name, false, loader)
    }

    fun method(owner: String, name: String, vararg parameters: String): Method =
        type(owner).getDeclaredMethod(name, *parameters.map(::type).toTypedArray())
            .apply { isAccessible = true }

    @Synchronized
    fun hook(method: Method, action: (XposedInterface.Chain) -> Any?) {
        method.isAccessible = true
        handles += module.hook(method)
            .setId("purequark.video.$name.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }

    @Synchronized
    fun rollback() {
        handles.asReversed().forEach { runCatching { it.unhook() } }
        handles.clear()
    }
}
