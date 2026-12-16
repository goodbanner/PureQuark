package com.purequark.app.feature.extension.store

internal class ChromeWebStoreProvider : ExtensionStoreProvider {
    override val id = ExtensionStoreProviderId.CHROME
    override fun parseDetailUrl(url: String): ExtensionStoreItem? =
        ExtensionStoreUrls.detail(url, "chromewebstore.google.com", "/detail/", id)

    override fun buildUpdateUrl(extensionId: String, currentVersion: String): String =
        ExtensionStoreUrls.CHROME_UPDATE + "?response=updatecheck&os=android&arch=arm64&prod=chromiumcrx" +
            "&prodchannel=stable&prodversion=${ExtensionStoreUrls.ENGINE_VERSION}&acceptformat=crx3&x=" +
            ExtensionStoreUrls.updateParameters(extensionId, currentVersion)
}
