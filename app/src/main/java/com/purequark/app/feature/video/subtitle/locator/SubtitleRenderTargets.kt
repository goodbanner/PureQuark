package com.purequark.app.feature.video.subtitle.locator

import com.purequark.app.compat.DexLocator
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Locate the actual Apollo action and renderer by protocol strings and call relationships. */
internal class SubtitleRenderTargets(dex: DexLocator, player: Class<*>) {
    private val loader = checkNotNull(player.classLoader)
    private val actionOwner = dex.resolveClass("subtitle.render.action.v1", { owner ->
        owner.declaredMethods.any {
            !it.isBridge && !Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType &&
                    it.parameterTypes.toList() == listOf(player, Map::class.java, Void::class.java)
        }
    }) { bridges ->
        with(dex) {
            strings(bridges, "NOTIFY_SUBTITLE").asSequence()
                .filter { it.name == "<init>" }
                .map { it.getClassInstance(loader) }.distinct().toList()
        }
    }
    val execute: Method = actionOwner.declaredMethods.single {
        !it.isBridge && !Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.toList() == listOf(player, Map::class.java, Void::class.java)
    }
    private val subtitle = actionOwner.declaredConstructors.asSequence()
        .flatMap { it.parameterTypes.asSequence() }.filter { it.isInterface }.distinct().single()
        .methods.single { it.returnType == Void.TYPE && it.parameterCount == 1 }.parameterTypes.single()
    private val renderer = dex.resolveClass("subtitle.render.helper.v1", { owner ->
        owner.methods.any { it.name == "renderSubtitle" && it.parameterTypes.toList() == listOf(subtitle) && it.returnType == Void.TYPE }
    }) { bridges ->
        with(dex) {
            strings(bridges, "subtitle stopped").asSequence().map { it.getClassInstance(loader) }
                .filter { owner -> owner.declaredMethods.any {
                    it.name == "renderSubtitle" && it.parameterTypes.toList() == listOf(subtitle)
                } }.distinct().toList()
        }
    }
    // @Keep Apollo renderer ABI, after the owner and parameter type have been discovered.
    val render: Method = renderer.getMethod("renderSubtitle", subtitle).also { check(it.returnType == Void.TYPE) }
}
