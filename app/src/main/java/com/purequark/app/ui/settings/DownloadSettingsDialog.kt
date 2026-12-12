package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import com.purequark.app.ui.components.DebugUi

internal object DownloadSettingsDialog {
    fun show(activity: Activity, parent: AlertDialog,
             onDismiss: (AlertDialog) -> Unit): AlertDialog {
        val dialog = DebugUi.builder(activity).setTitle("下载增强")
            .setMessage("选择文件后，点击夸克原有“下载”，选择夸克、ABDM 或 Gopeed。外部下载器会打开确认窗口。\n\nGopeed 无需启动 API 服务。外部下载暂不支持文件夹，一次最多转交 100 个文件。修改开关后请重启夸克。")
            .setPositiveButton("知道了", null).create()
        return DebugUi.show(activity, dialog, parent) { onDismiss(dialog) }
    }
}
