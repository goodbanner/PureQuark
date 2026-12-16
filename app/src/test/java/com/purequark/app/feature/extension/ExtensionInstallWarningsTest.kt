package com.purequark.app.feature.extension

import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.permission.ExtensionInstallWarnings
import org.junit.Assert.*
import org.junit.Test

class ExtensionInstallWarningsTest {
    private fun record(hosts: List<String>, permissions: List<String> = emptyList()) =
        ExtensionRecord("a".repeat(32), "Fixture", "1", "", 0, permissions, hosts, null, null)

    @Test fun hostWarningsAreDerivedAndDoNotGrantOptionalPermissions() {
        val scoped = ExtensionInstallWarnings.messages(record(listOf("*://*.discord.com/*", "https://raw.githubusercontent.com/*")))
        assertEquals(listOf("读取和更改您在所有 discord.com 网站和raw.githubusercontent.com上的数据"), scoped)
        assertEquals(listOf("读取和更改您在所有网站上的数据"), ExtensionInstallWarnings.messages(record(listOf("<all_urls>", "https://example.com/*"))))
        val other = ExtensionInstallWarnings.messages(record(listOf("chrome://favicon/*"), listOf("tabs", "storage")))
        assertTrue(other.any { it.contains("chrome://favicon/*") })
        assertTrue(other.contains("读取您的浏览记录"))
        assertFalse(other.any { it.contains("storage") })
    }
}
