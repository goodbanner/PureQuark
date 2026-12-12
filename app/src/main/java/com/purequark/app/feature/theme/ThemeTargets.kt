package com.purequark.app.feature.theme

import com.purequark.app.compat.DexLocator
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal data class ThemeTargets(
    val readMode: Method,
    val writeMode: Method,
    val readNight: Method,
    val writeNight: Method,
) {
    companion object {
        const val MODE_KEY = "setting_system_current_theme_mode"
        const val NIGHT_KEY = "setting_night_mode_default_close"

        fun resolve(locator: DexLocator): ThemeTargets {
            fun target(key: String, result: String, parameter: String, anchor: String): Method =
                locator.resolve("theme.$key", { method ->
                    !Modifier.isStatic(method.modifiers) && method.declaringClass.declaredFields.any {
                        it.type.name == "android.content.SharedPreferences"
                    } && method.returnType.name == result &&
                            method.parameterTypes.map { it.name } == listOf("java.lang.String", parameter)
                }) { bridges ->
                    with(locator) {
                        strings(bridges, anchor).filter { data ->
                            data.usingStrings.contains(MODE_KEY) && data.usingStrings.contains(NIGHT_KEY) ||
                                    data.usingStrings.contains("white") && data.usingStrings.contains("black")
                        }.flatMap { it.invokes }.filter {
                            it.returnTypeName == result &&
                                    it.paramTypeNames == listOf("java.lang.String", parameter) &&
                                    !Modifier.isStatic(it.modifiers) &&
                                    it.declaredClass?.fields?.any { field ->
                                        field.typeName == "android.content.SharedPreferences"
                                    } == true
                        }.mapNotNull { it.reflect() }
                    }
                }
            val targets = ThemeTargets(
                target("readMode", "int", "int", MODE_KEY),
                target("writeMode", "void", "int", MODE_KEY),
                target("readNight", "boolean", "boolean", NIGHT_KEY),
                target("writeNight", "void", "boolean", NIGHT_KEY),
            )
            val owners = listOf(targets.readMode, targets.writeMode, targets.readNight, targets.writeNight)
                .map { it.declaringClass }.distinct()
            check(owners.size == 1) { "Theme settings methods belong to different implementations" }
            val owner = owners.single()
            check(owner.declaredFields.any { it.type.name == "android.content.SharedPreferences" }) {
                "Theme settings storage is not SharedPreferences"
            }
            check(owner.declaredMethods.count {
                Modifier.isStatic(it.modifiers) && it.parameterCount == 0 && it.returnType == owner
            } == 1) { "Theme settings singleton is ambiguous" }
            return targets
        }
    }
}
