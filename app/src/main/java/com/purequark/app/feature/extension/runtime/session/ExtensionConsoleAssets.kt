package com.purequark.app.feature.extension.runtime.session

import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import com.purequark.app.feature.extension.runtime.offscreen.ExtensionOffscreenAssets
import org.json.JSONObject
import java.util.UUID

/** Original package documents share one process backend and receive distinct page contexts. */
internal class ExtensionConsoleAssets(
    private val packages: ExtensionPackageStore,
    private val id: String,
    private val generation: String,
    private val config: JSONObject,
    private val sources: Map<String, String>,
    private val page: String,
) {
    private val nonce = UUID.randomUUID().toString()
    private val offscreenNonce = UUID.randomUUID().toString()
    private val offscreen = ExtensionOffscreenAssets(packages, id, generation)
    val hostKey: String = UUID.randomUUID().toString()
    private data class Page(val document: String, val nonce: String, val popup: Boolean = false, @Volatile var seen: Long = System.nanoTime())
    private val pages = java.util.concurrent.ConcurrentHashMap<String, Page>()
    fun validate(document: String) {
        val address = checkNotNull(com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress.parse(document))
        check(packages.resource(id, generation, address.path) != null) { "Extension document missing" }
    }
    @JvmOverloads fun open(document: String, popup: Boolean = false): String {
        val address = checkNotNull(com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress.parse(document))
        check(packages.resource(id, generation, address.path) != null) { "Extension document missing" }
        val expired = System.nanoTime() - java.util.concurrent.TimeUnit.MINUTES.toNanos(30)
        pages.entries.removeIf { it.value.seen < expired }
        pages.entries.firstOrNull { !popup && !it.value.popup && it.value.document == document }?.let { entry ->
            entry.value.seen = System.nanoTime()
            return "_pq/pages/${entry.key}/console.html"
        }
        check(pages.size < 64) { "Extension page limit" }
        val ticket = UUID.randomUUID().toString()
        pages[ticket] = Page(address.document, UUID.randomUUID().toString(), popup)
        return "_pq/pages/$ticket/console.html"
    }
    fun release(ticket: String) { pages[ticket]?.takeIf { it.popup }?.let { pages.remove(ticket, it) } }
    fun valid(document: String, ticket: String): Boolean {
        if (ticket == nonce && document == page) return true
        return pages[ticket]?.let { it.seen = System.nanoTime(); it.document == document } == true
    }
    fun generated(path: String, base: String): Pair<String, ByteArray>? {
        val content = when (path) {
            "_pq/$hostKey/backend.html" -> "<!doctype html><meta charset=\"utf-8\"><title>扩展后台</title><script src=\"${base}_pq/router.js\"></script><script src=\"backend.js\" defer></script>"
            "_pq/$hostKey/backend.js" -> backend(base)
            "_pq/console.html" -> "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><title>原版管理控制台</title><style>html,body{margin:0;width:100%;height:100%;overflow:hidden}body{font:14px sans-serif}#status{padding:20px;line-height:1.7;white-space:pre-line}iframe{display:block;width:100%;height:100%;border:0}</style><script src=\"router.js\"></script><script src=\"console.js\" defer></script></head><body><div id=\"status\" role=\"status\">正在启动原版后台，请稍候…</div></body></html>"
            "_pq/router.js" -> sources.getValue("extension-message-router.js")
            "_pq/console.js" -> "self.__PQ_CONSOLE=${JSONObject().put("id", id).put("page", page).put("nonce", nonce).put("ticket", nonce).put("base", base)};\n" + sources.getValue("extension-session-client.js") + "\n" + sources.getValue("extension-console.js")
            "_pq/background.js" -> script(base, true)
            "_pq/options-bridge.js" -> script(base, false)
            "_pq/original-options.html" -> original(base)
            else -> when {
                path.startsWith("_pq/offscreen/") -> offscreen.document(path.removePrefix("_pq/offscreen/"), base)
                path.startsWith("_pq/offscreen-bridge/") && path.endsWith(".html.js") -> {
                    val document = path.removePrefix("_pq/offscreen-bridge/").removeSuffix(".js")
                    check(ExtensionResourcePath.entry(document) != null)
                    script(base, worker = false, document = document, offscreenDocument = true)
                }
                path.startsWith("_pq/pages/") -> {
                    val parts = path.removePrefix("_pq/pages/").split('/')
                    val ticket = parts.firstOrNull() ?: return null
                    val entry = pages[ticket] ?: return null
                    entry.seen = System.nanoTime()
                    if (parts.size != 2) return null
                    when (parts[1]) {
                        "console.html" -> {
                            // This client relays its MessageChannel to the process backend; routing lives there.
                            val router = if (entry.popup) "" else "<script src=\"${base}_pq/router.js\"></script>"
                            val status = if (entry.popup) "" else "<div id=\"status\" role=\"status\">正在连接扩展后台…</div>"
                            "<!doctype html><html><head><meta charset=\"utf-8\"><meta name=\"viewport\" content=\"width=device-width,initial-scale=1\"><style>html,body{margin:0;height:100%;overflow:hidden}iframe{width:100%;height:100%;border:0;display:block}</style>$router<script src=\"console.js\" defer></script></head><body>$status</body></html>"
                        }
                        "console.js" -> "self.__PQ_CONSOLE=${JSONObject().put("id", id).put("page", entry.document).put("nonce", entry.nonce).put("ticket", ticket).put("base", base).put("frame", "original.html").put("popup", entry.popup)};\n" + sources.getValue("extension-session-client.js") + "\n" + sources.getValue("extension-console.js")
                        "original.html" -> original(base, entry.document, "${base}_pq/pages/$ticket/bridge.js")
                        "bridge.js" -> script(base, worker = false, document = entry.document, pageNonce = entry.nonce, popup = entry.popup)
                        else -> return null
                    }
                }
                else -> return null
            }
        }
        val type = if (path.endsWith(".html")) "text/html; charset=utf-8" else "application/javascript; charset=utf-8"
        return type to content.toByteArray()
    }
    private fun backend(base: String): String {
        val permissions = config.getJSONObject("manifest").optJSONArray("permissions")
        val hasOffscreen = permissions != null && (0 until permissions.length()).any { permissions.optString(it) == "offscreen" }
        val settings = JSONObject().put("id", id).put("key", hostKey).put("base", base).put("probePage", page)
            .put("background", config.getString("background")).put("offscreenNonce", offscreenNonce)
            .put("offscreenPermission", hasOffscreen)
            .put("readinessMessage", config.optJSONObject("readinessMessage"))
        return "self.__PQ_BACKEND=$settings;\n" + listOf("extension-diagnostics.js", "extension-offscreen-host.js",
            "extension-background-host.js").joinToString("\n") { sources.getValue(it) }
    }
    private fun script(base: String, worker: Boolean, document: String = page, offscreenDocument: Boolean = false, pageNonce: String = nonce, popup: Boolean = false): String {
        val settings = JSONObject(config.toString()).put("worker", worker).put("base", base).put("console", true)
            .put("page", document).put("offscreen", offscreenDocument).put("popup", popup)
            .put("pageNonce", if (offscreenDocument) offscreenNonce else pageNonce).put("contextId", UUID.randomUUID().toString())
        return buildString {
            append("self.__PQ_CONFIG=$settings;\n")
            append(sources.getValue("extension-diagnostics.js"))
            if (!worker) {
                val suffix = if (document.contains('?') || document.contains('#')) "" else "+location.search+location.hash"
                append("history.replaceState(null,'',${JSONObject.quote("/$document")}$suffix);\n")
                append(sources.getValue(if (offscreenDocument) "extension-offscreen-transport.js" else "extension-page-transport.js"))
            }
            append(sources.getValue("extension-ports.js"))
            append(sources.getValue("extension-user-scripts-api.js"))
            append(sources.getValue("extension-offscreen-runtime.js"))
            append(sources.getValue("extension-network.js"))
            append(sources.getValue("extension-runtime.js"))
        }
    }
    private fun original(base: String, document: String = page, bridge: String = "${base}_pq/options-bridge.js"): String {
        if(document=="_pq-host.html")return "<!doctype html><html><head><script src=\"$bridge\"></script></head><body></body></html>"
        val address = checkNotNull(com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress.parse(document))
        val html = checkNotNull(packages.resource(id, generation, address.path)) { "Original extension page missing" }.readText()
        val head = Regex("<head\\b[^>]*>", RegexOption.IGNORE_CASE)
        check(head.containsMatchIn(html)) { "Original extension head missing" }
        val mapped = Regex("\\b(src|href)=\"([^\"]+)\"").replace(html) { match ->
            if(match.groupValues[2].startsWith('#'))return@replace match.value
            val uri = java.net.URI(match.groupValues[2])
            if(uri.isAbsolute || uri.rawAuthority != null)return@replace match.value
            val resource = checkNotNull(ExtensionResourcePath.entry(java.net.URI(address.path).resolve(match.groupValues[2]).toString())) { "Invalid page resource" }
            "${match.groupValues[1]}=\"${base}ext/$resource\""
        }
        val insertion=checkNotNull(head.find(mapped)).range.last+1
        return mapped.substring(0,insertion)+"<script src=\"$bridge\"></script>"+mapped.substring(insertion)
    }
}
