package com.purequark.app.feature.download

import java.net.URI

/** Authenticated data is transient; never include it in logs or exception messages. */
internal class DownloadInfo(val name: String, val url: String, headers: Map<String, String>, val size: Long) {
    val headers = headers.toMap()

    init {
        val uri = runCatching { URI(url) }.getOrNull()
        require(uri != null && uri.scheme in setOf("http", "https") && !uri.host.isNullOrEmpty() &&
                uri.rawUserInfo == null && url.length <= 32768) { "下载链接无效" }
        require(name.isNotBlank() && name !in setOf(".", "..") && name.length <= 1024 &&
                name.none { it == '/' || it == '\\' || it.code < 32 }) { "文件名无效" }
        require(headers.keys.all { it in setOf("Cookie", "Referer", "User-Agent") } &&
                headers.values.all { it.length <= 65536 && it.none { c -> c == '\r' || c == '\n' || c == '\u0000' } }) {
            "下载请求头无效"
        }
    }

    override fun toString(): String = "DownloadInfo(redacted)"
}
