package com.purequark.app.feature.extension.runtime.userscript

import java.net.URI

/** Chrome URL match patterns; unsupported schemes never become a wider HTTP grant. */
internal object ExtensionScriptMatch {
    private val pattern = Regex("(\\*|https?|file|ftp)://([^/]*)(/.*)")
    fun validate(value: String) {
        if (value == "<all_urls>") return
        val parts = checkNotNull(pattern.matchEntire(value)) { "Unsupported URL match pattern" }
        val host = parts.groupValues[2]
        check(host == "*" || host.startsWith("*.") && !host.drop(2).contains('*') || !host.contains('*')) { "Invalid match host" }
        check(host.isNotEmpty() || parts.groupValues[1] == "file") { "Missing match host" }
        check(!host.contains('@') && !host.contains(':') && !host.contains('?') && !host.contains('#') &&
                host.none(Char::isWhitespace) && value.length <= 4096) { "Invalid match authority" }
    }
    fun matches(pattern: String, value: String): Boolean = runCatching {
        validate(pattern)
        val url = URI(value)
        if (url.scheme !in setOf("http", "https") || url.host == null || url.rawUserInfo != null) return false
        if (pattern == "<all_urls>") return true
        val parts = checkNotNull(this.pattern.matchEntire(pattern)).groupValues
        if (parts[1] != "*" && parts[1] != url.scheme) return false
        val host = parts[2].lowercase()
        val actual = url.host.lowercase()
        if (host != "*" && !(if (host.startsWith("*.")) actual == host.drop(2) || actual.endsWith(host.drop(1)) else actual == host)) return false
        wildcard(parts[3], (url.rawPath.ifEmpty { "/" }) + (url.rawQuery?.let { "?$it" } ?: ""))
    }.getOrDefault(false)
    private fun wildcard(pattern: String, value: String): Boolean = Regex(buildString {
        append('^')
        for (character in pattern) append(when (character) { '*' -> ".*"; else -> Regex.escape(character.toString()) })
        append('$')
    }).matches(value)
}
