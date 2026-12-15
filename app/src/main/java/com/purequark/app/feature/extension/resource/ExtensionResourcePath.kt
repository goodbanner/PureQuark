package com.purequark.app.feature.extension.resource

import java.net.URI

/** Package names are literal ZIP names; URL decoding is performed exactly once at the boundary. */
internal object ExtensionResourcePath {
    fun entry(value: String): String? {
        if (value.isEmpty() || value.startsWith('/') || value.any { it == '\\' || it == ':' || it.code < 32 } ||
            value.split('/').any { it.isEmpty() || it == "." || it == ".." }) return null
        return value
    }

    fun request(raw: String): String? = runCatching {
        val uri = URI(raw)
        if (uri.isAbsolute || uri.rawAuthority != null || uri.rawQuery != null || uri.rawFragment != null) return null
        val path = uri.path ?: return null
        // Encoded separators must not change the package path's structure.
        if (Regex("%(?:2f|5c)", RegexOption.IGNORE_CASE).containsMatchIn(raw)) return null
        entry(path.removePrefix("/"))
    }.getOrNull()
}
