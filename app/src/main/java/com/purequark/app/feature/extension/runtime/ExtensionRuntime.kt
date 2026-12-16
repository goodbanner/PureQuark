package com.purequark.app.feature.extension.runtime

import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState

/** Imported metadata must never imply a running extension or a successful Chrome API. */
internal object ExtensionRuntime {
    fun canEnable(state: ExtensionUiState, record: ExtensionRecord): Boolean =
        record.packageGeneration != null && (state.developerMode || record.install?.provider != null)

    const val AVAILABLE = false
    const val UNAVAILABLE_REASON = "当前仅支持原版控制台及受限用户脚本验证，尚未实现完整扩展 API"
}
