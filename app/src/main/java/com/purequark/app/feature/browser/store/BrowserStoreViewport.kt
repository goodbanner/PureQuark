package com.purequark.app.feature.browser.store

import java.util.WeakHashMap

/** U4 adapter: a desktop HTTP identity must not opt the store into overview scaling. */
internal class BrowserStoreViewport(
    private val readWide: (Any) -> Boolean,
    private val writeWide: (Any, Boolean) -> Unit,
    private val readOverview: (Any) -> Boolean,
    private val writeOverview: (Any, Boolean) -> Unit,
) : AutoCloseable {
    private data class Saved(val wide: Boolean, val overview: Boolean)
    private val saved = WeakHashMap<Any, Saved>()

    fun apply(web: Any, url: String, normal: Boolean) {
        if (url.startsWith("javascript:", true)) return
        if (!normal || !BrowserStoreUserAgent.requiresDesktop(url)) { restore(web); return }
        saved.getOrPut(web) { Saved(readWide(web), readOverview(web)) }
        if (readOverview(web)) writeOverview(web, false)
        if (readWide(web)) writeWide(web, false)
    }

    fun restore(web: Any) {
        val original = saved.remove(web) ?: return
        // A later user/host preference takes precedence over the value we applied.
        if (!readWide(web)) writeWide(web, original.wide)
        if (!readOverview(web)) writeOverview(web, original.overview)
    }

    override fun close() { saved.keys.toList().forEach(::restore) }
}
