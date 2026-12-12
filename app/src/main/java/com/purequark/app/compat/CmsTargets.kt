package com.purequark.app.compat

import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object CmsTargets {
    fun resolve(locator: DexLocator): Method = locator.resolve("popup.cms.read", { method ->
        method.returnType == String::class.java &&
                method.parameterTypes.toList() == listOf(String::class.java) &&
                !Modifier.isStatic(method.modifiers)
    }) { bridges ->
        with(locator) {
            strings(bridges, "cmsCode").flatMap { it.invokes }.filter { data ->
                if (data.returnTypeName != "java.lang.String" ||
                    data.paramTypeNames != listOf("java.lang.String") ||
                    !data.className.startsWith("com.ucpro.feature.navigation.cms.")
                ) false else {
                    val owner = data.declaredClass ?: return@filter false
                    val literals = owner.methods.flatMap { it.usingStrings }.toSet()
                    "pack_file_save_path" in literals && "is_whole" in literals &&
                            "_icon" in literals && "_icon_night" in literals
                }
            }.mapNotNull { it.reflect() }
        }
    }
}
