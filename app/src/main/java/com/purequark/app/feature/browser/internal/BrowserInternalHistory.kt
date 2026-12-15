package com.purequark.app.feature.browser.internal

/** Used only if U4 rejects pushState for a custom-scheme document. Normal history remains native. */
internal class BrowserInternalHistory {
    private val routes = mutableListOf<BrowserInternalRoute>()
    private var cursor = -1
    val current: BrowserInternalRoute? get() = routes.getOrNull(cursor)
    val canBack: Boolean get() = cursor > 0
    val canForward: Boolean get() = cursor >= 0 && cursor < routes.lastIndex
    fun reset(route: BrowserInternalRoute) { routes.clear(); routes += route; cursor = 0 }
    fun push(route: BrowserInternalRoute) {
        if (current == route) return
        if (cursor < routes.lastIndex) routes.subList(cursor + 1, routes.size).clear()
        routes += route; cursor = routes.lastIndex
    }
    fun back(): BrowserInternalRoute? { if (!canBack) return null; cursor--; return current }
    fun forward(): BrowserInternalRoute? { if (!canForward) return null; cursor++; return current }
}

