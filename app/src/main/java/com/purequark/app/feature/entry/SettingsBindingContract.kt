package com.purequark.app.feature.entry

import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal object SettingsBindingContract {
    fun find(methods: Array<Method>, adapter: Class<*>, view: Class<*>): Method {
        val matches = methods.filter { method ->
            if (Modifier.isStatic(method.modifiers) || method.returnType != Void.TYPE ||
                method.parameterCount != 2 || method.parameterTypes[1] != adapter
            ) false else {
                method.parameterTypes[0].methods.any {
                    it.name == "getHeaderView" && it.parameterCount == 0 && it.returnType == view
                }
            }
        }
        check(matches.size == 1) { "Settings list binder is missing or ambiguous: ${matches.size}" }
        return matches.single()
    }
}
