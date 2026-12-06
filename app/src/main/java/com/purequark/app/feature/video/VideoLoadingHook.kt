package com.purequark.app.feature.video

/** Skip only the guide branches inside W0; retain the host's ordinary onStart path. */
internal class VideoLoadingHook(private val hooks: VideoHookGroup) {
    private val selectingGuide = ThreadLocal<Boolean>()

    fun install() {
        val layout = VideoOptionsHook.LAYOUT
        val start = hooks.method(layout, "W0", "boolean", "boolean")
        val data = hooks.method(layout, "getCloudPlayLoadingData")
        val manager = hooks.method("com.ucpro.feature.video.cloud.playguide.b", "k")
        check(data.returnType.name == "com.ucpro.feature.video.cloud.playguide.CloudPlayLoadingData")
        check(manager.returnType == Boolean::class.javaPrimitiveType)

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
