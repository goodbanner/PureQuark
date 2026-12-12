package com.purequark.app.compat

import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal data class TabletTargets(
    val simple: Method,
    val contextual: Method,
    val identity: Method,
    val signing: Method,
    val account: Method,
) {
    companion object {
        fun resolve(locator: DexLocator): TabletTargets {
            fun direct(key: String, result: String, params: List<String>, vararg anchors: String): Method =
                locator.resolve("tablet.$key", { method ->
                    (if (method.returnType.isArray) method.returnType.canonicalName else method.returnType.name) == result &&
                            method.parameterTypes.map { it.name } == params
                }) { bridges ->
                    with(locator) {
                        strings(bridges, *anchors).filter {
                            it.returnTypeName == result && it.paramTypeNames == params &&
                                    it.usingStrings.containsAll(anchors.toList())
                        }.mapNotNull { it.reflect() }
                    }
                }
            val contextual = direct("context", "boolean", listOf("android.content.Context"),
                "is_pad_cms_override_v1", "is_pad_local_v1")
            val simple = direct("simple", "boolean", emptyList(), "LargeScreenHelper isPad() error = ")
            check(simple.declaringClass == contextual.declaringClass)
            check(Modifier.isStatic(simple.modifiers) && Modifier.isStatic(contextual.modifiers))
            val identity = direct("identity", "java.lang.String", listOf("java.lang.String", "boolean", "boolean"),
                "UBICpParam", "dt", "pad", "fold", "phone")
            val signing = direct("signing", "byte[]", listOf("java.util.TreeMap", "java.lang.String"),
                "client_identity:", "client_info", "sign", "request_id")
            val account = direct("account", "java.util.HashMap", emptyList(),
                "cms_account_center_uc_params", "uc_param_str=", "dt")
            return TabletTargets(simple, contextual, identity, signing, account)
        }
    }
}
