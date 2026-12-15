package com.purequark.app.feature.extension.permission

import com.purequark.app.feature.extension.model.ExtensionRecord

internal data class ExtensionPermissionMessage(val message: String, val submessages: List<String> = emptyList())

/** Display declared permission warnings; this does not grant APIs or emulate developerPrivate. */
internal object ExtensionPermissionPresentation {
    private val groups = listOf(
        setOf("tabs", "webNavigation", "history") to "读取您的浏览记录",
        setOf("notifications") to "显示通知",
        setOf("clipboardWrite") to "修改您复制和粘贴的数据",
        setOf("clipboardRead") to "读取您复制和粘贴的数据",
        setOf("downloads") to "管理您的下载内容",
        setOf("bookmarks") to "读取和更改您的书签",
        setOf("management") to "管理您的扩展程序、应用和主题",
        setOf("geolocation") to "读取您的位置信息",
        setOf("debugger") to "访问网页调试功能",
        setOf("privacy") to "更改隐私相关设置",
        setOf("proxy") to "更改代理设置",
        setOf("desktopCapture", "tabCapture") to "捕获屏幕或标签页内容",
    )
    private val withoutStandaloneMessage = setOf(
        "storage", "unlimitedStorage", "idle", "contextMenus", "alarms", "webRequest",
        "webRequestBlocking", "cookies", "declarativeNetRequestWithHostAccess", "scripting",
        "userScripts", "offscreen", "publicSuffix", "activeTab", "declarativeNetRequest",
        "declarativeNetRequestFeedback", "favicon",
    )

    fun messages(record: ExtensionRecord): List<ExtensionPermissionMessage> = buildList {
        val requested = record.permissions.toSet()
        for ((apis, message) in groups) if (apis.any(requested::contains)) add(ExtensionPermissionMessage(message))
        val known = groups.flatMap { it.first }.toSet() + withoutStandaloneMessage
        val unknown = requested.filterNot(known::contains).sorted()
        if (unknown.isNotEmpty()) add(ExtensionPermissionMessage("其他声明的权限", unknown))
    }

    fun siteLabel(record: ExtensionRecord): String = when (record.access) {
        com.purequark.app.feature.extension.model.HostAccess.ON_CLICK -> "点击扩展程序时"
        com.purequark.app.feature.extension.model.HostAccess.ON_SITE -> "在指定网站上"
        com.purequark.app.feature.extension.model.HostAccess.ALL_SITES ->
            if ("<all_urls>" in record.hosts) "在所有网站上" else "在声明的网站范围内"
    }
}

