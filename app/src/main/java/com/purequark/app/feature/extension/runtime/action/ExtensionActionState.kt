package com.purequark.app.feature.extension.runtime.action

import com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress
import org.json.JSONObject

/** Session-scoped browser action state. Tab overrides never change the user's pin preference. */
internal class ExtensionActionState(manifest: JSONObject, name: String,
    private val validate: (String) -> Unit, private val changed: () -> Unit = {}) {
    private val declared = manifest.optJSONObject("action") ?: manifest.optJSONObject("browser_action")
        ?: manifest.optJSONObject("page_action")
    private val defaults = JSONObject().put("available", declared != null).put("enabled", true)
        .put("title", declared?.optString("default_title")?.takeIf { it.isNotBlank() } ?: name)
        .put("popup", declared?.optString("default_popup").orEmpty()).put("badgeText", "")
        .put("badgeBackgroundColor", "#666666").put("badgeTextColor", "#ffffff")
    private val global = JSONObject()
    private val perTab = mutableMapOf<Int, JSONObject>()
    init { icon(declared?.opt("default_icon"))?.let { defaults.put("icon", it) } }

    @Synchronized fun snapshot(tab: Int? = null): JSONObject = JSONObject(defaults.toString()).apply {
        global.keys().forEach { put(it, global.get(it)) }
        perTab[tab]?.let { overrides -> overrides.keys().forEach { put(it, overrides.get(it)) } }
    }
    @Synchronized fun removeTab(tab: Int) { perTab.remove(tab) }
    @Synchronized fun handle(method: String, argument: JSONObject): Any {
        val tab = if (argument.has("tabId")) argument.getInt("tabId").also { require(it >= 0) } else null
        val field = when (method.removePrefix("get").removePrefix("set")) {
            "Popup" -> "popup"; "Title" -> "title"; "BadgeText" -> "badgeText"
            "BadgeBackgroundColor" -> "badgeBackgroundColor"; "BadgeTextColor" -> "badgeTextColor"
            "Icon" -> "icon"; else -> "enabled"
        }
        if (method in setOf("getPopup", "getTitle", "getBadgeText", "getBadgeBackgroundColor", "getBadgeTextColor", "isEnabled"))
            return snapshot(tab).get(field)
        check(method in setOf("setPopup", "setTitle", "setBadgeText", "setBadgeBackgroundColor", "setBadgeTextColor", "setIcon", "enable", "disable")) { "Unsupported action operation" }
        val value: Any = when (method) {
            "enable" -> true; "disable" -> false
            "setPopup" -> argument.getString("popup").also { if (it.isNotEmpty()) validate(checkNotNull(ExtensionPageAddress.parse(it)).document) }
            "setTitle" -> argument.getString("title").take(512)
            "setBadgeText" -> argument.getString("text").take(64)
            "setBadgeBackgroundColor", "setBadgeTextColor" -> argument.get("color").also {
                check(it is String && it.length <= 64 || it is org.json.JSONArray && it.length() == 4 && (0..3).all { i -> it.getInt(i) in 0..255 }) { "Invalid action color" }
            }
            else -> if(argument.has("iconData"))argument.getString("iconData").also {
                check(it.length in 1..350000 && java.util.Base64.getDecoder().decode(it).size <= 256*1024) { "Action image is too large" }
            } else checkNotNull(icon(argument.opt("path"))) { "Invalid packaged action icon" }
        }
        val target = if (tab == null) global else perTab.getOrPut(tab) { check(perTab.size < 256); JSONObject() }
        if(method=="setIcon") {
            target.put(if(argument.has("iconData"))"iconData" else "icon",value)
            target.put(if(argument.has("iconData"))"icon" else "iconData",JSONObject.NULL)
        } else target.put(field, value)
        changed(); return JSONObject.NULL
    }
    private fun icon(value: Any?): String? = when (value) {
        is String -> value
        is JSONObject -> value.keys().asSequence().mapNotNull { key -> key.toIntOrNull()?.let { it to value.optString(key) } }
            .minByOrNull { kotlin.math.abs(it.first - 32) }?.second
        else -> null
    }?.takeIf { com.purequark.app.feature.extension.resource.ExtensionResourcePath.entry(it) != null }
}
