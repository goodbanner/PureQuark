package com.purequark.app.compat

import java.lang.reflect.Method

internal data class VideoGuideTargets(val start: Method, val data: Method, val enabled: Method) {
    companion object {
        private const val ANCHOR = "prepareAsync.cloudPlayLoading | fid="

        fun resolve(locator: DexLocator): VideoGuideTargets {
            val start = locator.resolve("video.guide.start", {
                it.returnType == Void.TYPE && it.parameterTypes.map { type -> type.name } == listOf("boolean", "boolean")
            }) { bridges ->
                with(locator) {
                    strings(bridges, ANCHOR, "pstart_guide_dur", "pstart_guide").filter {
                        it.returnTypeName == "void" && it.paramTypeNames == listOf("boolean", "boolean")
                    }.mapNotNull { it.reflect() }
                }
            }
            val data = locator.resolve("video.guide.data", {
                it.declaringClass == start.declaringClass && it.parameterCount == 0 &&
                        it.returnType.name == "com.ucpro.feature.video.cloud.playguide.CloudPlayLoadingData"
            }) { bridges ->
                with(locator) {
                    strings(bridges, ANCHOR).flatMap { it.invokes }.filter {
                        it.className == start.declaringClass.name && it.paramCount == 0 &&
                                it.returnTypeName == "com.ucpro.feature.video.cloud.playguide.CloudPlayLoadingData"
                    }.mapNotNull { it.reflect() }
                }
            }
            val enabled = locator.resolve("video.guide.enabled", {
                it.parameterCount == 0 && it.returnType == Boolean::class.javaPrimitiveType &&
                        it.declaringClass.name.startsWith("com.ucpro.feature.video.cloud.playguide.")
            }) { bridges ->
                with(locator) {
                    strings(bridges, ANCHOR).flatMap { it.invokes }.filter {
                        it.returnTypeName == "boolean" && it.paramCount == 0 &&
                                it.className.startsWith("com.ucpro.feature.video.cloud.playguide.") &&
                                it.declaredClass?.methods?.flatMap { method -> method.usingStrings }
                                    ?.contains("video_cloud_play_normal_loading_config") == true
                    }.mapNotNull { it.reflect() }
                }
            }
            return VideoGuideTargets(start, data, enabled)
        }
    }
}
