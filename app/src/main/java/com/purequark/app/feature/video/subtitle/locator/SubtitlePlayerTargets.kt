package com.purequark.app.feature.video.subtitle.locator

import android.view.View
import com.purequark.app.feature.video.subtitle.runtime.SubtitleMediaSource
import com.purequark.app.compat.DexLocator
import java.lang.reflect.Method
import java.lang.reflect.Field
import java.lang.reflect.Modifier

/** Semantic DEX lookup with source-field and public Apollo ABI validation. */
internal class SubtitlePlayerTargets(private val dex: DexLocator) {
    val panel: Method = dex.resolve("subtitle.probe.panel.v1", { method ->
        val params = method.parameterTypes
        !Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE &&
                View::class.java.isAssignableFrom(method.declaringClass) && params.size == 2 &&
                params[0] == List::class.java && runCatching {
            params[1].getMethod("getIndex").returnType == Integer.TYPE
        }.getOrDefault(false)
    }) { bridges ->
        with(dex) {
            val anchors = listOf("list", "cloud_video_arrow_down.svg", "#ff222222", "#ffffffff")
            strings(bridges, *anchors.toTypedArray())
                .filter { it.usingStrings.containsAll(anchors) }.mapNotNull { it.reflect() }
        }
    }

    val option: Method = dex.resolve("subtitle.probe.option.v1", {
        !Modifier.isStatic(it.modifiers) && it.returnType == Integer.TYPE &&
                it.parameterTypes.toList() == listOf(String::class.java, String::class.java)
    }) { bridges ->
        with(dex) {
            strings(bridges, "rw.global.runtime_loglevel", "rw.instance.smooth_switch_video")
                .mapNotNull { it.reflect() }
        }
    }

    private val owner: Class<*> = option.declaringClass
    val metadata: Method = dex.resolve("subtitle.probe.metadata.v1", {
        it.declaringClass == owner && !Modifier.isStatic(it.modifiers) &&
                it.parameterCount == 0 && runCatching {
            List::class.java.isAssignableFrom(it.returnType.getField("trackList").type)
        }.getOrDefault(false)
    }) { bridges ->
        with(dex) {
            strings(bridges, "UnsatisfiedLinkError calling _nativeGetMetaData2")
                .mapNotNull { it.reflect() }
        }
    }

    // This JNI callback and the following public Apollo APIs are @Keep ABI,
    // not the host's obfuscated application methods. Reject an ABI mismatch.
    val prepare: Method = dex.resolve("subtitle.probe.prepare.v1", {
        it.declaringClass == owner && !Modifier.isStatic(it.modifiers) &&
                it.returnType == Void.TYPE && it.parameterCount == 0
    }) { bridges ->
        with(dex) {
            strings(bridges, "prepareAsync. Will call nativePrepare()", "State must be INITIALIZED when calling prepare(). Current state is ")
                .mapNotNull { it.reflect() }
        }
    }
    // Read the fields actually supplied by prepareAsync to nativePrepare, rather
    // than retaining version-specific private field names or stale URL arguments.
    private fun sourceField(key: String, accepts: (Field) -> Boolean): Field = dex.resolveField(key, { field ->
        field.declaringClass == owner && !Modifier.isStatic(field.modifiers) && accepts(field)
    }) { bridges ->
        bridges.asSequence().mapNotNull { it.getMethodData(prepare) }.flatMap { it.usingFields.asSequence() }
            .filter { it.usingType.isRead() }.mapNotNull {
                runCatching { it.field.getFieldInstance(checkNotNull(owner.classLoader)) }.getOrNull()
            }.distinct().toList()
    }
    private val source: Field = sourceField("subtitle.player.source.v1") { it.type == String::class.java }
    private val headers: Field = sourceField("subtitle.player.headers.v1") { Map::class.java.isAssignableFrom(it.type) }
    fun source(player: Any): SubtitleMediaSource = SubtitleMediaSource.create(source.get(player), headers.get(player))
    val position: Method = owner.getMethod("getCurrentPosition").also { check(it.returnType == Integer.TYPE) }
    val duration: Method = owner.getMethod("getDuration").also { check(it.returnType == Integer.TYPE) }
    val playing: Method = owner.getMethod("isPlaying").also { check(it.returnType == java.lang.Boolean.TYPE) }
    val seeks: List<Method> = owner.declaredMethods.filter {
        !Modifier.isStatic(it.modifiers) && it.name == "seekTo" &&
            it.parameterTypes.firstOrNull() in setOf(Integer.TYPE, java.lang.Long.TYPE)
    }
    val lifecycle: List<Method> = owner.declaredMethods.filter {
        !Modifier.isStatic(it.modifiers) && it.name in setOf(
            "setDataSource", "smoothSwitchVideo", "reset", "release", "stop")
    }

    init {
        check(lifecycle.any { it.name == "release" } && lifecycle.any { it.name == "setDataSource" })
    }
}
