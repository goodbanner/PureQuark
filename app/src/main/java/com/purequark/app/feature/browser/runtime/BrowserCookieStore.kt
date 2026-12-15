package com.purequark.app.feature.browser.runtime

import com.purequark.app.feature.extension.runtime.network.ExtensionCookieStore

/** U4 environment binding only. Never substitutes Android WebView's unrelated cookie jar. */
internal class BrowserCookieStore(loader: ClassLoader) : ExtensionCookieStore {
    private val type = loader.loadClass("com.uc.webview.export.CookieManager")
    // U4 may wait for host initialization here. Constructing the adapter during
    // Application.onCreate must not call into the kernel on the main thread.
    private val store by lazy { checkNotNull(type.getMethod("getInstance").invoke(null)) }
    private val read = type.getMethod("getCookie", String::class.java)
    private val write = type.getMethod("setCookie", String::class.java, String::class.java)
    override fun get(url: String): String? = read.invoke(store, url) as? String
    override fun set(url: String, cookie: String) { write.invoke(store, url, cookie) }
}
