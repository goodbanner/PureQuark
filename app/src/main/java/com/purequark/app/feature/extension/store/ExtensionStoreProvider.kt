package com.purequark.app.feature.extension.store

import com.purequark.app.feature.extension.install.ExtensionPackageDownloader
import com.purequark.app.feature.extension.install.ExtensionVersion
import com.purequark.app.feature.extension.update.ExtensionUpdateManifest
import java.net.URI
import java.net.URLEncoder

internal enum class ExtensionStoreProviderId(val wireName: String) {
    CHROME("chrome"), EDGE("edge");

    companion object {
        fun fromWire(value: String): ExtensionStoreProviderId? = entries.firstOrNull { it.wireName == value }
    }
}

internal data class ExtensionStoreItem(
    val providerId: ExtensionStoreProviderId,
    val extensionId: String,
    val detailUrl: String,
)

/** Blocking network methods must be called on a worker, never the browser or UI thread. */
internal interface ExtensionStoreProvider {
    val id: ExtensionStoreProviderId
    fun parseDetailUrl(url: String): ExtensionStoreItem?
    fun buildUpdateUrl(extensionId: String, currentVersion: String = "0"): String
    fun queryUpdate(extensionId: String, currentVersion: String = "0"): ExtensionUpdateManifest? {
        val url = buildUpdateUrl(extensionId, currentVersion)
        return ExtensionUpdateManifest.parse(ExtensionPackageDownloader().fetchManifest(url, id), id, extensionId, url)
    }
}

internal object ExtensionStoreProviders {
    private val providers = listOf(ChromeWebStoreProvider(), EdgeAddonsProvider())
    fun get(id: ExtensionStoreProviderId): ExtensionStoreProvider = providers.first { it.id == id }
}

internal object ExtensionStoreUrls {
    const val ENGINE_VERSION = "144.0.7559.86"
    const val CHROME_UPDATE = "https://clients2.google.com/service/update2/crx"
    const val EDGE_UPDATE = "https://edge.microsoft.com/extensionwebstorebase/v1/crx"
    private val idPattern = Regex("[a-p]{32}")

    fun validId(id: String): Boolean = idPattern.matches(id)
    fun endpoint(id: ExtensionStoreProviderId): String = if (id == ExtensionStoreProviderId.CHROME) CHROME_UPDATE else EDGE_UPDATE
    fun query(value: String): String = URLEncoder.encode(value, "UTF-8")
    fun updateParameters(extensionId: String, currentVersion: String): String {
        require(validId(extensionId)) { "扩展 ID 无效" }
        val version = ExtensionVersion.parse(currentVersion)
        return query("id=$extensionId&v=$version&installsource=ondemand&uc")
    }

    fun detail(url: String, host: String, prefix: String, provider: ExtensionStoreProviderId): ExtensionStoreItem? {
        val uri = try { URI(url) } catch (_: Exception) { return null }
        if (uri.scheme != "https" || uri.host?.lowercase() != host || uri.rawUserInfo != null ||
            uri.port !in listOf(-1, 443) || uri.rawFragment != null || uri.rawQuery != null ||
            uri.rawPath != uri.path || !uri.path.startsWith(prefix)) return null
        val segments = uri.path.removePrefix(prefix).split('/')
        if (segments.size !in 1..2 || segments.any { it.isEmpty() || !it.matches(Regex("[A-Za-z0-9_-]+")) }) return null
        val extensionId = segments.last()
        if (!validId(extensionId)) return null
        return ExtensionStoreItem(provider, extensionId, "https://$host$prefix${segments.joinToString("/")}")
    }
}
