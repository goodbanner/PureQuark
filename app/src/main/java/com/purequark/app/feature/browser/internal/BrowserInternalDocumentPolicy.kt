package com.purequark.app.feature.browser.internal

/** A loadData document may have an opaque dialog origin even while its history URL is internal. */
internal object BrowserInternalDocumentPolicy {
    enum class Result { ALLOW, WAIT_FOR_URL, REJECT }
    fun check(source: String, currentUrl: String, href: String): Result {
        if (BrowserInternalRoute.parse(href) == null) return Result.REJECT
        // Opaque callback serialization is not authentication: the host also checks the
        // exact WebView identity, an unguessable document token, and the main-frame URL.
        val sourceAllowed = BrowserInternalRoute.parse(source) != null ||
            source in setOf("", "null", "about:blank") || source.startsWith("data:", true)
        if (!sourceAllowed) return Result.REJECT
        if (BrowserInternalRoute.parse(currentUrl) != null) return Result.ALLOW
        return if (currentUrl in setOf("", "about:blank")) Result.WAIT_FOR_URL else Result.REJECT
    }
    fun kind(value: String): String = when {
        BrowserInternalRoute.parse(value) != null -> "internal"
        value.isEmpty() -> "empty"
        value == "null" -> "opaque"
        value == "about:blank" -> "blank"
        value.startsWith("data:", true) -> "data"
        else -> "external"
    }
}
