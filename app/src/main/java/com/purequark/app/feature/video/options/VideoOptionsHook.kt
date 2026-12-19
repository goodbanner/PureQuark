package com.purequark.app.feature.video.options

import com.purequark.app.feature.video.VideoHookGroup
import java.lang.reflect.Method

/** Host option scopes; startup orchestration lives in VideoFeature. */
internal class VideoOptionsHook {
    private val qualityPanel = ThreadLocal<Boolean>()
    private val qualityCheck = ThreadLocal<Boolean>()
    private val audioPanel = ThreadLocal<Boolean>()
    private val audioCheck = ThreadLocal<Boolean>()
    fun install(hooks: VideoHookGroup) {
        val resolution = "$VIDEO.model.Resolution"
        val store = "com.quark.kmp.base.kmp_base.mvi.Store"
        val continuation = "kotlin.coroutines.Continuation"
        val audio = "$VIDEO.model.AudioEffect"
        val bool = "boolean"

        // Each coroutine invocation gets its own scope, including re-entry on resume.
        // Never keep a ThreadLocal set while a coroutine is suspended.
        scoped(hooks, qualityPanel, hooks.method(
            $$"$$PANEL$b", "b", resolution, bool))
        scoped(hooks, qualityCheck, hooks.method(
            "$VIDEO.redux.middleware.ItemSwitchResolutionMiddlewareAction",
            "i", resolution, store, continuation))
        scoped(hooks, audioPanel, hooks.method(PANEL, "z", audio))
        scoped(hooks, audioCheck, hooks.method(
            "$VIDEO.redux.middleware.ItemSwitchAudioMiddlewareAction",
            "e", audio, "java.lang.String", store, continuation))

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
        hooks.hook(hooks.method("iy2.b", "c", store, resolution)) { chain ->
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

    fun installBadges(hooks: VideoHookGroup) {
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
