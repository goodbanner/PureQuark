package com.purequark.app.feature.browser.internal

import java.net.URI

/** Only our exact origin and supported routes are privileged. No wildcard quark:// handler. */
internal data class BrowserInternalRoute(val id: String? = null, val section: String? = null, val view: String? = null, val page: String? = null) {
    val url: String get() = BASE + when {
        id != null -> "?id=$id" + (view?.let { "&view=$it" } ?: "") + (page?.let { "&page=" + java.net.URLEncoder.encode(it, "UTF-8") } ?: "")
        section != null -> "?section=$section"
        else -> ""
    }
    companion object {
        const val BASE = "quark://extensions/"
        fun parse(value: String?): BrowserInternalRoute? = runCatching {
            val uri = URI(value ?: return null)
            if (!uri.scheme.equals("quark", true) || !uri.host.equals("extensions", true) ||
                uri.rawUserInfo != null || uri.port != -1 || uri.path !in listOf("", "/") ||
                uri.rawFragment != null) return null
            val parameters = if (uri.rawQuery.isNullOrEmpty()) emptyMap() else {
                val pairs = uri.rawQuery.split('&').map { item ->
                    val parts = item.split('=', limit = 2)
                    if (parts.size != 2) return null
                    parts[0] to parts[1]
                }
                if (pairs.map { it.first }.distinct().size != pairs.size) return null
                pairs.toMap()
            }
            if (parameters.keys.any { it !in setOf("id", "section", "view", "page") }) return null
            val id = parameters["id"]
            val section = parameters["section"]
            val view = parameters["view"]
            val page = parameters["page"]?.let { java.net.URLDecoder.decode(it, "UTF-8") }
            if (id != null && !id.matches(Regex("[a-p]{32}"))) return null
            if (section != null && section !in setOf("shortcuts", "sites")) return null
            if (id != null && section != null) return null
            if (view != null && (view !in setOf("options", "page") || id == null)) return null
            if (view == "page" && (page == null || com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress.parse(page) == null)) return null
            if (page != null && view != "page") return null
            BrowserInternalRoute(id, section, view, page)
        }.getOrNull()
    }
}
