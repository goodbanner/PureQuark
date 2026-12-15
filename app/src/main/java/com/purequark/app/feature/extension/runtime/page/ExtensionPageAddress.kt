package com.purequark.app.feature.extension.runtime.page

import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import java.net.URI

/** A package document and its navigation state; never a filesystem path or another extension. */
internal data class ExtensionPageAddress(val document: String, val path: String) {
    companion object {
        fun parse(value: String): ExtensionPageAddress? = runCatching {
            val uri = URI(value)
            if (value.length > 8192 || value.any { it == '\\' || it.code < 32 } || uri.isAbsolute || uri.rawAuthority != null || value.startsWith('/') ||
                uri.rawPath != uri.path || !uri.path.endsWith(".html", true)) return null
            val path = ExtensionResourcePath.entry(uri.path) ?: return null
            ExtensionPageAddress(value, path)
        }.getOrNull()
        fun fromUrl(id: String, value: String): ExtensionPageAddress? = runCatching {
            val uri = URI(value)
            if (uri.scheme != "chrome-extension" || uri.host != id || uri.port != -1 || uri.rawUserInfo != null) return null
            parse(uri.rawPath.removePrefix("/") + (uri.rawQuery?.let { "?$it" } ?: "") + (uri.rawFragment?.let { "#$it" } ?: ""))
        }.getOrNull()
    }
}
