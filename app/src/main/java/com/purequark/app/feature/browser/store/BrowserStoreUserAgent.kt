package com.purequark.app.feature.browser.store

import java.util.WeakHashMap
import java.net.URI

internal class BrowserStoreUserAgent(
    private val read: (Any) -> String?,
    private val write: (Any, String?) -> Unit,
    private val version: () -> String,
    private val report: (String) -> Unit,
) : AutoCloseable {
    private data class Override(val original: String?, val applied: String)
    private val overrides = WeakHashMap<Any, Override>()
    private val missed = WeakHashMap<Any, String>()
    private var closed = false

    fun beforeNavigation(web: Any, url: String, normalTab: Boolean) {
        if (url.startsWith("javascript:", true)) return
        if (closed || !normalTab || !requiresDesktop(url)) { restore(web); return }
        val desktop = identity(url, version()) ?: run { report("VERSION_UNAVAILABLE"); restore(web); return }
        val current = read(web)
        val previous = overrides[web]
        if (previous?.applied == desktop && current == desktop) return
        // Preserve a host UA preference changed while the store was open.
        val original = if (previous != null && current == previous.applied) previous.original else current
        write(web, desktop)
        val verified = read(web) == desktop
        report("APPLIED store=${if (BrowserStoreBridge.origin(url) == "https://microsoftedge.microsoft.com") "edge" else "chrome"} verified=$verified")
        if (!verified) return
        overrides[web] = Override(original, desktop)
        missed.remove(web)
    }

    fun pageStarted(web: Any, url: String, normalTab: Boolean) {
        if (closed || !normalTab || !requiresDesktop(url)) { restore(web); return }
        val active = overrides[web]
        if ((active == null || read(web) != active.applied) && missed[web] != url) {
            missed[web] = url
            // Setting UA during a committed request can trigger a reload; wait for the next navigation.
            report("NAVIGATION_MISSED")
        }
    }

    fun restore(web: Any) {
        val saved = overrides[web] ?: return
        // A later explicit host preference wins over the value captured before our override.
        if (read(web) == saved.applied) write(web, saved.original)
        overrides.remove(web)
        missed.remove(web)
    }

    override fun close() {
        if (closed) return
        closed = true
        var failure: Exception? = null
        overrides.keys.toList().forEach { web ->
            try { restore(web) } catch (error: Exception) { failure = error }
        }
        failure?.let { throw it }
    }

    companion object {
        fun requiresDesktop(url: String): Boolean = when (BrowserStoreBridge.origin(url)) {
            "https://chromewebstore.google.com" -> true
            "https://microsoftedge.microsoft.com" -> runCatching {
                val uri = URI(url)
                val path = uri.rawPath.orEmpty()
                (path == "/addons" || path.startsWith("/addons/")) && uri.normalize().rawPath == path &&
                        !Regex("%2[ef]|%5c|%0[ad]", RegexOption.IGNORE_CASE).containsMatchIn(path)
            }.getOrDefault(false)
            else -> false
        }
        fun identity(url: String, version: String): String? {
            if (!requiresDesktop(url)) return null
            val value = desktop(version) ?: return null
            return if (BrowserStoreBridge.origin(url) == "https://microsoftedge.microsoft.com") "$value Edg/$version" else value
        }
        fun desktop(version: String): String? = version.takeIf { it.matches(Regex("[1-9][0-9]{0,4}(?:\\.[0-9]{1,6}){3}")) }?.let {
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$it Safari/537.36"
        }
    }
}
