package com.purequark.app.feature.extension.runtime.userscript

import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.model.HostAccess
import com.purequark.app.feature.extension.permission.ExtensionAccessPolicy

internal object ExtensionUserScriptPolicy {
    fun allowed(state: ExtensionUiState, record: ExtensionRecord?, url: String, privateMode: Boolean): Boolean {
        if (privateMode || record == null || !com.purequark.app.feature.extension.runtime.ExtensionRuntime.canEnable(state, record) || !record.enabled || !record.userScriptsAllowed) return false
        val origin = ExtensionAccessPolicy.origin(url) ?: return false
        return origin !in state.blockedSites &&
            (record.access == HostAccess.ALL_SITES || record.access == HostAccess.ON_SITE && origin in record.sites) &&
            record.hosts.any { ExtensionScriptMatch.matches(it, url) }
    }
}
