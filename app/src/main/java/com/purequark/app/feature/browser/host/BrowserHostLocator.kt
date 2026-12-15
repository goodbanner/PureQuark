package com.purequark.app.feature.browser.host

import com.purequark.app.compat.DexLocator

internal object BrowserHostLocator {
    fun bootstrap(loader:ClassLoader):BrowserHostTargets? =
        runCatching { Class.forName("com.ucpro.feature.webwindow.WebWindow",false,loader) }
            .getOrNull()?.takeIf(BrowserHostTargets::valid)?.let { BrowserHostTargets(it) }

    fun resolve(dex: DexLocator, loader: ClassLoader): BrowserHostTargets {
        // This named Java contract is validated on every install, with DexKit fallback.
        val direct = runCatching { Class.forName("com.ucpro.feature.webwindow.WebWindow", false, loader) }
            .getOrNull()?.takeIf(BrowserHostTargets::valid)
        val type = direct ?: dex.resolveClass("browser.window", BrowserHostTargets::valid) { bridges ->
            with(dex) {
                strings(bridges, "WebWindow").mapNotNull { it.reflect()?.declaringClass }
            }
        }
        val transition = dex.resolve("browser.page_transition", { method ->
            method.declaringClass == type && !java.lang.reflect.Modifier.isStatic(method.modifiers) &&
                method.returnType == Void.TYPE && method.parameterTypes.toList() == listOf(Integer.TYPE)
        }) { bridges ->
            type.declaredMethods.filter { method ->
                method.returnType == Void.TYPE && method.parameterTypes.toList() == listOf(Integer.TYPE) &&
                    bridges.mapNotNull { it.getMethodData(method) }.any { data ->
                        val calls=data.invokes.filter { it.className == type.name }.map { it.name }.toSet()
                        calls.containsAll(setOf("getHomePageLayer","getWebPageLayer","getWebView","getAddressBar","setIcon"))
                    }
            }
        }
        return BrowserHostTargets(type, transition)
    }
}

