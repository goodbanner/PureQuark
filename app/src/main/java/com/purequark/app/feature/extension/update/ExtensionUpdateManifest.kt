package com.purequark.app.feature.extension.update

import com.purequark.app.feature.extension.install.ExtensionPackageDownloader
import com.purequark.app.feature.extension.install.ExtensionVersion
import com.purequark.app.feature.extension.store.ExtensionStoreProviderId
import com.purequark.app.feature.extension.store.ExtensionStoreUrls
import java.io.ByteArrayInputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element
import org.xml.sax.ErrorHandler
import org.xml.sax.SAXParseException

internal data class ExtensionUpdateManifest(
    val providerId: ExtensionStoreProviderId,
    val extensionId: String,
    val version: String,
    val packageUrl: String,
    val sha256: String,
    val minimumBrowserVersion: String? = null,
    val manifestUrl: String = ExtensionStoreUrls.endpoint(providerId),
) {
    companion object {
        const val MAX_BYTES = 64 * 1024

        /** The source URL must be the trusted HTTPS URL actually fetched by the caller. */
        fun parse(xml: ByteArray, providerId: ExtensionStoreProviderId, expectedId: String, manifestUrl: String): ExtensionUpdateManifest? {
            return try { parseChecked(xml, providerId, expectedId, manifestUrl) }
            catch (error: IllegalArgumentException) { throw error }
            catch (error: Exception) { throw IllegalArgumentException("商店更新清单无法安全解析", error) }
        }

        private fun parseChecked(xml: ByteArray, providerId: ExtensionStoreProviderId, expectedId: String, manifestUrl: String): ExtensionUpdateManifest? {
            require(ExtensionStoreUrls.validId(expectedId)) { "扩展 ID 无效" }
            ExtensionPackageDownloader.validateManifestUrl(manifestUrl, providerId)
            require(xml.size in 1..MAX_BYTES) { "商店更新清单过大" }
            val text = Charsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(xml)).toString()
            // Mandatory before parsing, including on Android parsers which lack Xerces security features.
            require('\u0000' !in text && !Regex("<!\\s*(?:DOCTYPE|ENTITY)", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
                "商店更新清单禁止 DTD 和外部实体"
            }
            val factory = DocumentBuilderFactory.newInstance().apply {
                isNamespaceAware = true
                isValidating = false
                isExpandEntityReferences = false
            }
            for ((feature, enabled) in listOf(
                "http://apache.org/xml/features/disallow-doctype-decl" to true,
                "http://xml.org/sax/features/external-general-entities" to false,
                "http://xml.org/sax/features/external-parameter-entities" to false,
                "http://apache.org/xml/features/nonvalidating/load-external-dtd" to false,
            )) {
                try { factory.setFeature(feature, enabled) } catch (_: javax.xml.parsers.ParserConfigurationException) {
                    // The mandatory UTF-8 DTD rejection and rejecting resolver remain active.
                }
            }
            val builder = factory.newDocumentBuilder().apply {
                setEntityResolver { _, _ -> throw SecurityException("商店更新清单禁止外部实体") }
                setErrorHandler(object : ErrorHandler {
                    override fun warning(exception: SAXParseException) = Unit
                    override fun error(exception: SAXParseException): Unit = throw exception
                    override fun fatalError(exception: SAXParseException): Unit = throw exception
                })
            }
            val document = builder.parse(ByteArrayInputStream(text.toByteArray(Charsets.UTF_8)))
            require(document.doctype == null) { "商店更新清单禁止 DTD" }
            val root = document.documentElement
            require(root.localName == "gupdate" && root.namespaceURI == "http://www.google.com/update2/response" &&
                root.getAttribute("protocol") == "2.0") { "商店更新清单格式无效" }
            var elements = 0
            fun limit(element: Element, depth: Int) {
                require(depth <= 12 && ++elements <= 256) { "商店更新清单结构过大" }
                children(element).forEach { limit(it, depth + 1) }
            }
            limit(root, 0)
            val apps = children(root).filter { it.localName == "app" }
            require(apps.size == 1 && apps.single().getAttribute("appid") == expectedId) { "商店更新清单 ID 不匹配" }
            val app = apps.single()
            require(app.namespaceURI == root.namespaceURI && app.getAttribute("status") in listOf("", "ok")) { "商店未提供可安装版本" }
            val checks = children(app).filter { it.localName == "updatecheck" }
            require(checks.size == 1 && checks.single().namespaceURI == root.namespaceURI) { "商店更新清单重复或缺少版本" }
            val check = checks.single()
            if (check.getAttribute("status") == "noupdate") return null
            require(check.getAttribute("status") == "ok") { "商店未提供可安装版本" }
            val version = ExtensionVersion.parse(check.getAttribute("version"))
            require(version > ExtensionVersion.ZERO) { "商店版本无效" }
            val hash = check.getAttribute("hash_sha256").lowercase()
            require(hash.matches(Regex("[0-9a-f]{64}"))) { "商店未提供 SHA-256 校验值" }
            val minimum = check.getAttribute("prodversionmin").takeIf { it.isNotEmpty() }?.also { ExtensionVersion.parse(it) }
            return ExtensionUpdateManifest(providerId, expectedId, version.toString(), check.getAttribute("codebase"), hash, minimum, manifestUrl)
                .also { ExtensionPackageDownloader.validatePackageUrl(it.packageUrl, it) }
        }

        private fun children(parent: Element): List<Element> = (0 until parent.childNodes.length)
            .mapNotNull { parent.childNodes.item(it) as? Element }
    }
}
