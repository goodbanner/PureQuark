package com.purequark.app.feature.extension.runtime.network

/** The browser adapter supplies the normal-profile cookie store; the transport owns credential policy. */
internal interface ExtensionCookieStore {
    fun get(url: String): String?
    fun set(url: String, cookie: String)
}
