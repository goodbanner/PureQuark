package com.purequark.app.ui.extension

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.RadioButton
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.HostAccess
import com.purequark.app.feature.extension.permission.ExtensionAccessPolicy
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

internal object ExtensionSitePermissionsPanel {
    fun create(c: Context, record: ExtensionRecord, origin: String?, repository: ExtensionRepository,
        back: () -> Unit, manage: () -> Unit): View = Theme.column(c).apply {
        addView(Theme.row(c).apply {
            setPadding(Theme.dp(c,12),Theme.dp(c,4),Theme.dp(c,24),Theme.dp(c,4))
            addView(ExtensionViews.icon(c,ExtensionIconDrawable.Kind.BACK,"返回",back))
            addView(ExtensionViews.singleLine(c,record.name),LinearLayout.LayoutParams(0,-2,1f))
        })
        addView(ExtensionViews.note(c,"网站访问权限"))
        val choices = listOf(
            HostAccess.ON_CLICK to "点击扩展程序时",
            HostAccess.ON_SITE to ("在 " + ExtensionAccessPolicy.label(origin) + " 上"),
            HostAccess.ALL_SITES to if("<all_urls>" in record.hosts) "在所有网站上" else "在声明的网站范围内",
        )
        for ((access,label) in choices) {
            val enabled=access!=HostAccess.ON_SITE || origin!=null
            val selected=access==record.access && (access!=HostAccess.ON_SITE || origin in record.sites)
            val choose={
                if(enabled){repository.access(record.id,access,origin);back()}
            }
            addView(Theme.row(c).apply {
                val radio=RadioButton(c).apply {
                    isChecked=selected;isEnabled=enabled
                    buttonTintList=android.content.res.ColorStateList.valueOf(Theme.accent(c))
                    setOnClickListener { choose() }
                    contentDescription=label
                }
                addView(radio,LinearLayout.LayoutParams(Theme.dp(c,32),Theme.dp(c,40)).apply { marginEnd=Theme.dp(c,12) })
                addView(Theme.text(c,label,14f),LinearLayout.LayoutParams(0,-2,1f))
                Theme.clickable(this,choose);isEnabled=enabled
            })
        }
        addView(Theme.line(c))
        addView(ExtensionViews.action(c,"管理此扩展程序",ExtensionIconDrawable.Kind.SETTINGS,manage))
    }
}

