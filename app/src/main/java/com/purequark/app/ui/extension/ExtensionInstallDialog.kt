package com.purequark.app.ui.extension

import android.app.Activity
import android.app.Dialog
import android.widget.ImageView
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.permission.ExtensionInstallWarnings

/** Native confirmation cannot be spoofed by a marketplace's DOM. */
internal object ExtensionInstallDialog {
    fun show(activity: Activity, record: ExtensionRecord, update: Boolean = false,
             icon: ((ImageView) -> Unit)? = null, complete: (Boolean) -> Unit): Dialog {
        val warnings = ExtensionInstallWarnings.messages(record)
        return ExtensionConfirmationDialog.show(activity, record,
            if (update) "确认“${record.name}”的新权限" else "要添加“${record.name}”吗？",
            if (update) "确认并启用" else "添加扩展程序",
            if (warnings.isEmpty()) listOf("无额外声明权限") else listOf("该程序可以：") + warnings,
            icon = icon) { approved, _ -> complete(approved) }
    }

    fun enable(activity: Activity, repository: com.purequark.app.feature.extension.data.ExtensionRepository, record: ExtensionRecord) {
        if (record.install?.pendingApproval == true) show(activity, record, update = true) { approved ->
            if (approved) repository.enable(record.id, true, approved = true, expectedGeneration = record.packageGeneration)
        } else repository.enable(record.id, true)
    }
}
