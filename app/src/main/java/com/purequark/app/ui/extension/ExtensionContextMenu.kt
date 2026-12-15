package com.purequark.app.ui.extension

import android.content.Context
import android.text.TextUtils
import android.view.View
import android.widget.LinearLayout
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

internal object ExtensionContextMenu {
    fun create(c: Context, record: ExtensionRecord, repository: ExtensionRepository, close: () -> Unit,
        permissions: () -> Unit, details: () -> Unit, remove: () -> Unit, unavailable: () -> Unit): View =
        Theme.column(c).apply {
            fun item(label: String, action: () -> Unit): View = Theme.row(c).apply {
                setPadding(Theme.dp(c,16),Theme.dp(c,4),Theme.dp(c,12),Theme.dp(c,4))
                addView(Theme.text(c,label,14f).apply {
                    maxLines=2;ellipsize=TextUtils.TruncateAt.END
                },LinearLayout.LayoutParams(-1,-2))
                Theme.clickable(this,action)
            }
            addView(Theme.text(c,record.name,14f).apply {
                maxLines=1;ellipsize=TextUtils.TruncateAt.END;setTextColor(Theme.muted(c))
                setPadding(Theme.dp(c,16),Theme.dp(c,10),Theme.dp(c,12),Theme.dp(c,10))
            })
            addView(item("网站权限  ›") { close();permissions() })
            addView(item("管理网站权限") { close();details() })
            addView(Theme.line(c))
            addView(item(if(record.pinned)"从工具栏取消固定" else "固定在工具栏") {
                repository.pinAction(record.id,!record.pinned);close()
            })
            addView(item("选项") { close();unavailable() }.apply { isEnabled=record.options!=null })
            addView(item("移除扩展程序") { close();remove() })
            addView(Theme.line(c))
            addView(item("管理扩展程序") { close();details() })
            addView(item("查看网站权限") { close();permissions() })
        }
}
