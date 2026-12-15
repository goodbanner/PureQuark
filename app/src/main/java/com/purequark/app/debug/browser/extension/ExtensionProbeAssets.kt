package com.purequark.app.debug.browser.extension

import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import org.json.JSONObject
import java.util.UUID

/** Manual-session documents only. Original package scripts and styles are served unchanged. */
internal class ExtensionProbeAssets(
    private val packages: ExtensionPackageStore,
    private val record: ExtensionRecord,
    private val generation: String,
    private val config: JSONObject,
    private val sources: Map<String, String>,
    private val probe: JSONObject,
) {
    private val nonce = UUID.randomUUID().toString()

    fun generated(path: String, base: String): Pair<String, ByteArray>? {
        val content = when (path) {
            "_pq/probe.html" -> "<!doctype html><html><head><meta charset=\"utf-8\"><script src=\"router.js\"></script><script src=\"ports.js\"></script><script src=\"page.js\" defer></script></head><body>原版后台与页面诊断中</body></html>"
            "_pq/router.js" -> sources.getValue("extension-message-router.js")
            "_pq/ports.js" -> sources.getValue("extension-ports.js")
            "_pq/page.js" -> "self.__PQ_PROBE=${JSONObject(probe.toString()).put("id", record.id).put("pageNonce", nonce)};\n" +
                    sources.getValue("extension-probe.js")
            "_pq/background.js" -> script(base, true, null)
            "_pq/original-action.html" -> original("action.html", base)
            "_pq/original-options.html" -> original("options.html", base)
            "_pq/action-bridge.js" -> script(base, false, "action.html")
            "_pq/options-bridge.js" -> script(base, false, "options.html")
            else -> return null
        }
        return (if (path.endsWith(".html")) "text/html; charset=utf-8" else "application/javascript; charset=utf-8") to content.toByteArray()
    }

    private fun script(base: String, worker: Boolean, page: String?): String {
        val settings = JSONObject(config.toString()).put("worker", worker).put("base", base)
            .put("page", page).put("pageNonce", nonce).put("contextId", UUID.randomUUID().toString())
        return buildString {
            append("self.__PQ_CONFIG=$settings;\n")
            if (!worker) {
                // The original bundle dispatches UI initialization by /action or /options pathname.
                append("history.replaceState(null,'',${JSONObject.quote("/$page")});\n")
                append(sources.getValue("extension-page-transport.js"))
            }
            append(sources.getValue("extension-ports.js"))
            append(sources.getValue("extension-runtime.js"))
        }
    }

    private fun original(page: String, base: String): String {
        val html = checkNotNull(packages.resource(record.id, generation, page)) { "Original extension page missing" }.readText()
        val bridge = if (page == "action.html") "action-bridge.js" else "options-bridge.js"
        val prefix = "<script src=\"${base}_pq/$bridge\"></script>"
        check(html.contains("<head>")) { "Original extension head missing" }
        val mapped = Regex("\\b(src|href)=\"([^\"]+)\"").replace(html) { match ->
            val resource = checkNotNull(ExtensionResourcePath.entry(match.groupValues[2])) { "Invalid page resource" }
            "${match.groupValues[1]}=\"${base}ext/$resource\""
        }
        return mapped.replaceFirst("<head>", "<head>$prefix")
    }
}
