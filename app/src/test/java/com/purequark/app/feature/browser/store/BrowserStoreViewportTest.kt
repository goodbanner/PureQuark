package com.purequark.app.feature.browser.store

import org.junit.Assert.*
import org.junit.Test

class BrowserStoreViewportTest {
    @Test fun desktopIdentityDoesNotEnableOverviewAndOtherTabsKeepTheirSettings() {
        val first = Any(); val second = Any()
        val wide = mutableMapOf(first to true, second to true)
        val overview = mutableMapOf(first to true, second to false)
        val policy = BrowserStoreViewport({ wide.getValue(it) }, { web, value -> wide[web] = value },
            { overview.getValue(it) }, { web, value -> overview[web] = value })
        policy.apply(first, "https://chromewebstore.google.com/", true)
        assertFalse(wide.getValue(first)); assertFalse(overview.getValue(first))
        assertTrue(wide.getValue(second)); assertFalse(overview.getValue(second))
        policy.apply(first, "javascript:void(0)", true)
        assertFalse(wide.getValue(first))
        policy.apply(first, "https://example.org", true)
        assertTrue(wide.getValue(first)); assertTrue(overview.getValue(first))
        policy.apply(second, "https://chromewebstore.google.com/", false)
        assertTrue(wide.getValue(second))
        policy.apply(second, "https://chromewebstore.google.com/", true)
        policy.close()
        assertTrue(wide.getValue(second)); assertFalse(overview.getValue(second))
    }
}
