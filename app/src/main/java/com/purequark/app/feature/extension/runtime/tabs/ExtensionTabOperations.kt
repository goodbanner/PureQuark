package com.purequark.app.feature.extension.runtime.tabs

import com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress
import org.json.JSONObject
import java.net.URI

/** Engine-independent input and ownership checks. The engine receives admitted URLs and tab IDs. */
internal class ExtensionTabOperations(
    private val tabs: ExtensionTabRegistry,
    private val browser: ExtensionBrowserService,
    private val validatePage: (String) -> Unit,
) {
    fun execute(id: String, operation: String, input: JSONObject): JSONObject {
        val argument = JSONObject(input.toString())
        if (operation == "tabs.remove") {
            val ids = argument.getJSONArray("ids")
            check(ids.length() in 1..64)
            repeat(ids.length()) { check(tabs.get(ids.getInt(it), id) != null) { "Tab unavailable" } }
            return browser.execute(id, operation, argument)
        }
        check(operation in setOf("tabs.create", "tabs.update")) { "Unsupported browser operation" }
        val properties = argument.getJSONObject("properties")
        check(properties.keys().asSequence().all { it in setOf("url", "active", "index", "openerTabId", "windowId") }) { "Unsupported tab property" }
        check(!properties.has("active") || properties.get("active") is Boolean) { "Invalid active property" }
        check(!properties.has("windowId") || properties.getInt("windowId") in setOf(1, -2)) { "Unknown window" }
        val url = properties.getString("url")
        check(url.length in 1..8192)
        val page = ExtensionPageAddress.fromUrl(id, url)
        if (page != null) validatePage(page.document)
        else {
            val uri = URI(url)
            check(uri.scheme in setOf("http", "https") && uri.host != null && uri.rawUserInfo == null) { "Unsupported or foreign tab URL" }
        }
        if (operation == "tabs.create") {
            check(!properties.has("index") || properties.getInt("index") >= 0) { "Invalid tab index" }
            check(!properties.has("openerTabId") || tabs.get(properties.getInt("openerTabId"), id) != null) { "Unknown opener tab" }
        } else {
            val tab = if (argument.has("id")) argument.getInt("id") else tabs.snapshot(extension = id).getJSONArray("tabs").let { items ->
                (0 until items.length()).map { items.getJSONObject(it) }.first { it.optBoolean("active") }.getInt("id")
            }
            check(tabs.get(tab, id) != null) { "Tab unavailable" }
            check(!properties.has("active") || properties.getBoolean("active")) { "Deactivation requires selecting another tab" }
            check(!properties.has("index") && !properties.has("openerTabId")) { "Not an update property" }
            argument.put("id", tab)
        }
        return browser.execute(id, operation, argument)
    }
}
