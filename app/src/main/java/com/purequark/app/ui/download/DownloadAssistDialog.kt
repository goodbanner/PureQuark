package com.purequark.app.ui.download

import android.app.Activity
import android.app.AlertDialog
import com.purequark.app.ui.components.DebugUi

internal object DownloadAssistDialog {
    enum class Destination(val title: String) { NATIVE("夸克下载"), ABDM("ABDM 下载"), GOPEED("Gopeed 下载") }

    fun choose(activity: Activity, count: Int, selected: (Destination) -> Unit, cancelled: () -> Unit) {
        var handled = false
        val dialog = DebugUi.builder(activity).setTitle("下载方式 · $count 项")
            .setItems(Destination.entries.map { it.title }.toTypedArray()) { _, index ->
                handled = true
                selected(Destination.entries[index])
            }.setNegativeButton("取消", null).create()
        DebugUi.show(activity, dialog, onDismiss = { if (!handled) cancelled() })
    }

    fun progress(activity: Activity, count: Int): AlertDialog =
        DebugUi.builder(activity).setTitle("下载助手")
            .setMessage("正在获取 $count 个文件的下载信息…").setCancelable(false).create()
            .also { DebugUi.show(activity, it) }
}
