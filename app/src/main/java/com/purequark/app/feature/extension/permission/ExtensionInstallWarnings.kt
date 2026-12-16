package com.purequark.app.feature.extension.permission

import com.purequark.app.feature.extension.model.ExtensionRecord

/** Human-readable consent, derived from declarations rather than a fixed screenshot. */
internal object ExtensionInstallWarnings {
    fun messages(record: ExtensionRecord): List<String> = buildList {
        val hosts = record.hosts.distinct()
        val websites = hosts.filter { it == "<all_urls>" || it.substringBefore("://") in setOf("*", "http", "https", "ftp", "file") }
        if (websites.any { it == "<all_urls>" || it in setOf("*://*/*", "http://*/*", "https://*/*") }) {
            add("读取和更改您在所有网站上的数据")
        } else if (websites.isNotEmpty()) {
            val labels = websites.map { pattern ->
                if (pattern.startsWith("file:")) "本地文件" else {
                    val host = pattern.substringAfter("://").substringBefore('/')
                    if (host.startsWith("*.")) "所有 ${host.removePrefix("*.")} 网站" else host
                }
            }.distinct()
            add("读取和更改您在${labels.joinToString("和")}上的数据")
        }
        addAll(ExtensionPermissionPresentation.messages(record).map { warning ->
            (listOf(warning.message) + warning.submessages).joinToString("\n")
        })
        // Keep non-web declarations visible without presenting raw URL patterns as websites.
        val other = hosts - websites.toSet()
        if (other.isNotEmpty()) add("其他声明的访问范围：\n${other.joinToString("\n")}")
    }
}
