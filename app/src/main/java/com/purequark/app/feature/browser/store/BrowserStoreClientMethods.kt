package com.purequark.app.feature.browser.store

import java.lang.reflect.Method

internal object BrowserStoreClientMethods {
    fun resolve(sdk: Class<*>, implementation: Class<*>?): List<Method> {
        val setters = sdk.methods.filter {
            it.name in setOf("setWebViewClient", "setWebChromeClient") && it.parameterCount == 1
        }
        val overrides = implementation?.takeIf(sdk::isAssignableFrom)?.let { type ->
            generateSequence(type) { it.superclass }.takeWhile { it != sdk }
                .flatMap { it.declaredMethods.asSequence() }.filter { method ->
                    setters.any { it.name == method.name && it.parameterTypes.contentEquals(method.parameterTypes) }
                }.toList()
        }.orEmpty()
        return (overrides + setters).distinct()
    }
}
