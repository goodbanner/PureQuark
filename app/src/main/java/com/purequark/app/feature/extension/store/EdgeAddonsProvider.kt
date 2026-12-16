package com.purequark.app.feature.extension.store

internal class EdgeAddonsProvider : ExtensionStoreProvider {
    override val id = ExtensionStoreProviderId.EDGE
    override fun parseDetailUrl(url: String): ExtensionStoreItem? =
        ExtensionStoreUrls.detail(url, "microsoftedge.microsoft.com", "/addons/detail/", id)

    override fun buildUpdateUrl(extensionId: String, currentVersion: String): String =
        ExtensionStoreUrls.EDGE_UPDATE + "?response=updatecheck&prodversion=${ExtensionStoreUrls.ENGINE_VERSION}&x=" +
            ExtensionStoreUrls.updateParameters(extensionId, currentVersion)
}
