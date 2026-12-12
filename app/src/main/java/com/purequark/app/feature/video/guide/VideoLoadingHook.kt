package com.purequark.app.feature.video.guide

import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.VideoGuideTargets

/** Skip only the guide branches inside W0; retain the host's ordinary onStart path. */
internal class VideoLoadingHook(private val hooks: VideoHookGroup) {
    private val selectingGuide = ThreadLocal<Boolean>()

    fun install() {
        val locator = DexLocator.current() ?: error("Dex locator has not been initialized")
        val targets = locator.batch { VideoGuideTargets.resolve(locator) }
        val start = targets.start
        val data = targets.data
        val manager = targets.enabled

        hooks.hook(start) { chain ->
            val previous = selectingGuide.get()
            selectingGuide.set(chain.getArg(0) == true)
            try {
                chain.proceed()
            } finally {
                if (previous == null) selectingGuide.remove() else selectingGuide.set(previous)
            }
        }
        // W0 selects the new guide only if k() is true AND loading data exists.
        // Keep k() true here to prevent falling back to the legacy guide, and
        // supply no loading data. The original method reaches normal onStart()
        // without entering WAITING or creating an animator/completion callback.
        hooks.hook(manager) { chain ->
            if (selectingGuide.get() == true) true else chain.proceed()
        }
        hooks.hook(data) { chain ->
            if (selectingGuide.get() == true) null else chain.proceed()
        }
    }
}
