package com.purequark.app.feature.browser.store

import java.util.WeakHashMap

internal class BrowserStoreNetworkPolicy {
    private data class Owner(val url: String, val identity: String)
    data class Applied(val changed: Boolean, val incomingMobile: Boolean, val verified: Boolean)
    private val owners = WeakHashMap<Any, Owner>()

    @Synchronized
    fun navigate(web: Any, url: String, normal: Boolean, version: String) {
        if (url.startsWith("javascript:", true)) return
        val identity = if (normal) BrowserStoreUserAgent.identity(url, version) else null
        if (identity == null) owners.remove(web) else owners[web] = Owner(url, identity)
    }

    @Synchronized
    fun forget(web: Any) { owners.remove(web) }

    @Synchronized
    fun clear() { owners.clear() }

    private fun rejection(web: Any?, url: String, mainUrl: String?, resourceType: String?): String? {
        val owner = owners[web] ?: return "unbound_web"
        val origin = BrowserStoreBridge.origin(owner.url) ?: return "invalid_owner"
        if (BrowserStoreBridge.origin(url) != origin) return "request_origin"
        if (resourceType == "0") {
            if (!BrowserStoreBridge.sameDocumentUrl(owner.url, url)) return "navigation_target"
        } else if (!mainUrl.isNullOrEmpty() && (!BrowserStoreUserAgent.requiresDesktop(mainUrl) ||
                    BrowserStoreBridge.origin(mainUrl) != origin)) return "main_document"
        return null
    }

    @Synchronized
    fun rejectionReason(web: Any?, url: String, mainUrl: String?, resourceType: String?): String? =
        rejection(web, url, mainUrl, resourceType)

    @Synchronized
    fun admits(web: Any?, url: String, mainUrl: String?, resourceType: String? = null): Boolean =
        rejection(web, url, mainUrl, resourceType) == null

    @Synchronized
    fun apply(
        web: Any?, url: String, mainUrl: String?, read: () -> Map<*, *>?,
        remove: (String) -> Unit, write: (String, String) -> Unit, resourceType: String? = null,
    ): Applied? {
        if (rejection(web, url, mainUrl, resourceType) != null) return null
        val owner = owners[web] ?: return null
        val headers = read() ?: return null
        val agents = headers.entries.filter { (it.key as? String)?.equals("User-Agent", true) == true }
        val incomingMobile = agents.any { entry ->
            val value = entry.value as? String ?: ""
            value.contains("Android", true) || value.contains("Mobile", true)
        }
        val changed = agents.size != 1 || agents.single().value != owner.identity
        if (changed) {
            agents.mapNotNull { it.key as? String }.forEach(remove)
            write("User-Agent", owner.identity)
        }
        val applied = read()?.entries?.filter { (it.key as? String)?.equals("User-Agent", true) == true }
        return Applied(changed, incomingMobile, applied?.size == 1 && applied.single().value == owner.identity)
    }
}
