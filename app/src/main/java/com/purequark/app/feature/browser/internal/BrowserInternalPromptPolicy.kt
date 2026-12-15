package com.purequark.app.feature.browser.internal

import org.json.JSONObject

/** Reserved bridge messages never belong in the browser's user-facing prompt UI. */
internal object BrowserInternalPromptPolicy {
    const val PREFIX = "PureQuarkManager:"
    const val REJECTED = """{"ok":false}"""
    const val RETRY = """{"ok":false,"retry":true}"""
    enum class Result { PASS, WAIT_FOR_URL, RECOVER, REJECT }
    data class Decision(val result: Result, val route: BrowserInternalRoute? = null)

    /** Only a ready handshake can request a fresh document, never a privileged action. */
    fun fallback(source: String, currentUrl: String, message: String): Decision {
        if (!message.startsWith(PREFIX)) return Decision(Result.PASS)
        val rejected = Decision(Result.REJECT)
        if (message.length > PREFIX.length + 37 + 8192) return rejected
        val separator = message.indexOf(':', PREFIX.length)
        if (separator < 0 || !message.substring(PREFIX.length, separator)
                .matches(Regex("[a-fA-F0-9]{8}(-[a-fA-F0-9]{4}){3}-[a-fA-F0-9]{12}"))) return rejected
        val input = runCatching { JSONObject(message.substring(separator + 1)) }.getOrNull() ?: return rejected
        if (input.optString("action") != "ready" || input.optString("id").isNotEmpty()) return rejected
        val href = input.optString("href")
        val requested = BrowserInternalRoute.parse(href) ?: return rejected
        return when (BrowserInternalDocumentPolicy.check(source, currentUrl, href)) {
            BrowserInternalDocumentPolicy.Result.WAIT_FOR_URL -> Decision(Result.WAIT_FOR_URL)
            BrowserInternalDocumentPolicy.Result.REJECT -> rejected
            BrowserInternalDocumentPolicy.Result.ALLOW -> {
                val current = BrowserInternalRoute.parse(currentUrl)
                if (current == requested) Decision(Result.RECOVER, current) else rejected
            }
        }
    }
}
