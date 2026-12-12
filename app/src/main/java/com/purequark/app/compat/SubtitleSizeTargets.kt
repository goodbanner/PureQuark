package com.purequark.app.compat

import android.view.View
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import org.luckypray.dexkit.annotations.DexKitExperimentalApi
import org.luckypray.dexkit.result.MethodData

/** Find only subtitle font calculations that consult the resolved tablet check. */
internal object SubtitleSizeTargets {
    private enum class Role(val id: String) {
        PLAYBACK("playback"), EXAMPLE("example"), LEGACY("legacy");

        fun accepts(method: Method): Boolean {
            if (!View::class.java.isAssignableFrom(method.declaringClass)) return false
            val params = method.parameterTypes
            return when (this) {
                PLAYBACK -> !Modifier.isStatic(method.modifiers) &&
                        method.returnType == Integer.TYPE && params.toList() == listOf(Integer.TYPE)
                EXAMPLE -> Modifier.isStatic(method.modifiers) && method.returnType == Void.TYPE &&
                        params.toList() == listOf(method.declaringClass, Integer.TYPE)
                LEGACY -> !Modifier.isStatic(method.modifiers) &&
                        method.returnType == java.lang.Float.TYPE && params.toList() == listOf(Integer.TYPE)
            }
        }
    }

    fun resolve(dex: DexLocator, tablet: Method): List<Method> = Role.entries.map { role ->
        dex.resolve("tablet.subtitle_size.${role.id}.v1", role::accepts) { bridges ->
            with(dex) {
                bridges.asSequence().mapNotNull { it.getMethodData(tablet) }.flatMap { it.callers.asSequence() }
                    .distinctBy { it.descriptor }.filter { candidate ->
                        val method = candidate.reflect() ?: return@filter false
                        role.accepts(method) && hasTabletScale(candidate) &&
                                candidate.declaredClass?.methods?.any { member ->
                                    member.usingStrings.any { it.contains("\u6211\u662f\u793a\u4f8b\u5b57\u5e55\u6837\u5f0f") }
                                } == true
                    }.mapNotNull { it.reflect() }.toList()
            }
        }.also { dex.verifyCall(it, tablet) }
    }

    @OptIn(DexKitExperimentalApi::class)
    private fun hasTabletScale(method: MethodData): Boolean = method.usingNumbers.any {
        (it.bitWidth == 32 && it.floatValue() == 1.5f) ||
                (it.bitWidth == 64 && it.doubleValue() == 1.5)
    }
}
