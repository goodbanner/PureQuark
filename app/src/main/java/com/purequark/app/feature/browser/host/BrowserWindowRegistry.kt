package com.purequark.app.feature.browser.host

import android.view.View
import java.util.WeakHashMap
import java.lang.ref.WeakReference

/** Weak keys and weak window references in entries avoid retaining destroyed tabs. */
internal class BrowserWindowRegistry<T> {
    private val entries = WeakHashMap<View, WeakReference<T>>()
    fun get(window: View): T? = entries[window]?.get()
    fun put(window: View, value: T) { entries[window] = WeakReference(value) }
    fun remove(window: View): T? = entries.remove(window)?.get()
}

