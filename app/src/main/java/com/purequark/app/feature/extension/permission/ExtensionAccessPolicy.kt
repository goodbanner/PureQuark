package com.purequark.app.feature.extension.permission

import java.net.URI
import java.util.Locale
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.HostAccess

internal object ExtensionAccessPolicy {
    fun origin(url: String): String? = runCatching {
        val uri = URI(url)
        val scheme = uri.scheme?.lowercase(Locale.ROOT)
        if (scheme !in setOf("http", "https") || uri.rawUserInfo != null) return null
        val host = uri.host?.lowercase(Locale.ROOT) ?: return null
        val port = uri.port.takeUnless { it == -1 || scheme == "https" && it == 443 || scheme == "http" && it == 80 }
        URI(scheme, null, host, port ?: -1, null, null, null).toASCIIString()
    }.getOrNull()

    fun label(origin: String?): String = origin?.let { runCatching { URI(it).authority }.getOrNull() } ?: "此页面"

    fun summary(record: ExtensionRecord, origin: String?): String = when {
        record.hosts.isEmpty() -> "不需要任何网站访问权限"
        record.access == HostAccess.ALL_SITES -> "在声明的网站范围内始终允许"
        record.access == HostAccess.ON_SITE && origin in record.sites -> "在此网站上始终允许"
        else -> "点击后允许"
    }
}

