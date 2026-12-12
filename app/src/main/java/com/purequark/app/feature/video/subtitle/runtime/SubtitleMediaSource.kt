package com.purequark.app.feature.video.subtitle.runtime

import java.net.URI

/** Sensitive playback source is memory-only. Never implement a logging toString. */
internal class SubtitleMediaSource private constructor(val url: String) {
    companion object {
        fun create(url: Any?, headers: Any?): SubtitleMediaSource {
            val raw = url as? String ?: error("source_missing")
            require(raw.isNotBlank() && raw.length <= 32_768 && raw.none { it == '\r' || it == '\n' || it == '\u0000' })
            val uri = URI(raw)
            val online = uri.scheme?.lowercase() in setOf("http", "https")
            require(online || uri.scheme == "file" || uri.scheme == null && raw.startsWith('/')) { "unsupported_source_scheme" }
            if (online) require(uri.host != null && uri.userInfo == null) { "unsupported_source_authority" }
            val values = (headers as? Map<*, *>).orEmpty().entries.associate { (name, value) ->
                val key = name as? String ?: error("invalid_header_name")
                val text = value as? String ?: error("invalid_header_value")
                require(key.length in 1..128 && key.all { it.isLetterOrDigit() && it.code < 128 || it in "!#$%&'*+-.^_`|~" })
                require(text.length <= 16_384 && text.none { it == '\r' || it == '\n' || it == '\u0000' })
                key to text
            }
            require(values.size <= 64 && values.entries.sumOf { it.key.length + it.value.length } <= 65_536)
            require(values.keys.none { it.equals("Range", true) || it.equals("Host", true) }) { "range_or_host_header_requires_review" }
            return SubtitleMediaSource(raw)
        }
    }
}
