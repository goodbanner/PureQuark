package com.purequark.app.ui.extension

import android.app.Activity
import android.app.Dialog
import android.content.Intent
import android.widget.Toast
import androidx.core.net.toUri
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.store.ExtensionStoreUrls

internal object ExtensionRemoveDialog {
    fun show(activity: Activity, record: ExtensionRecord, complete: (approved: Boolean, report: Boolean) -> Unit): Dialog =
        ExtensionConfirmationDialog.show(activity, record, "要删除“${record.name}”吗？", "删除",
            checkbox = if (record.install?.provider == "chrome") "举报滥用行为" else null, complete = complete)

    /** Open the store's report form after removal; checking the box never submits a report. */
    fun report(activity: Activity, record: ExtensionRecord) {
        if (record.install?.provider != "chrome" || !ExtensionStoreUrls.validId(record.id)) return
        val url = "https://chromewebstore.google.com/detail/${record.id}/report?utm_source=quark-remove-extension-dialog"
        runCatching { activity.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).setPackage(activity.packageName)) }
            .onFailure { Toast.makeText(activity, "无法打开举报页面", Toast.LENGTH_LONG).show() }
    }
}
