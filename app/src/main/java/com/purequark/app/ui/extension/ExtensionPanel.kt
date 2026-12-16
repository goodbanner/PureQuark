package com.purequark.app.ui.extension

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.runtime.ExtensionRuntime
import com.purequark.app.feature.extension.permission.ExtensionAccessPolicy
import com.purequark.app.ui.extension.ExtensionIconDrawable.Kind
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

internal object ExtensionPanel {
    fun create(c: Context, state: ExtensionUiState, origin: String?, repository: ExtensionRepository,
        close: () -> Unit, permissions: (String) -> Unit, more: (View, String) -> Unit,
        manage: (String?) -> Unit, explore: () -> Unit, unavailable: () -> Unit,
        activate: (View, String) -> Unit): View = Theme.column(c).apply {
        setPadding(0, Theme.dp(c,4), 0, Theme.dp(c,8))
        addView(ExtensionViews.title(c,"扩展程序",close))
        if (origin != null) addView(Theme.row(c).apply {
            val title = "允许在 " + ExtensionAccessPolicy.label(origin) + " 上使用扩展程序"
            addView(Theme.text(c,title,14f),LinearLayout.LayoutParams(0,-2,1f))
            addView(ExtensionViews.toggle(c,origin !in state.blockedSites) { repository.allowSite(origin,it) }
                .apply { contentDescription=title })
        })
        addView(Theme.line(c))
        when {
            state.loading -> addView(ExtensionViews.note(c,"正在读取扩展信息…"))
            state.error != null -> addView(ExtensionViews.note(c,checkNotNull(state.error)))
            state.extensions.isEmpty() -> addView(ExtensionViews.note(c,"尚未添加扩展程序"))
            else -> state.extensions.forEach { record -> addView(entry(c,record,origin,repository,ExtensionRuntime.canEnable(state,record),permissions,more,unavailable,activate)) }
        }
        addView(Theme.line(c))
        addView(Theme.row(c).apply {
            addView(ExtensionViews.image(c,Kind.PIN),LinearLayout.LayoutParams(Theme.dp(c,20),Theme.dp(c,20)).apply {
                marginEnd=Theme.dp(c,24)
            })
            addView(Theme.text(c,"固定到工具栏"),LinearLayout.LayoutParams(0,-2,1f))
            addView(ExtensionViews.toggle(c,state.menuPinned) { repository.pinMenu(it) })
        })
        addView(ExtensionViews.action(c,"探索更多扩展程序",Kind.STORE,explore))
        addView(ExtensionViews.action(c,"管理扩展",Kind.SETTINGS) { manage(null) })
    }
    private fun entry(c: Context, record: ExtensionRecord, origin: String?, repository: ExtensionRepository, canEnable: Boolean, permissions: (String)->Unit,
        more: (View,String)->Unit, unavailable: ()->Unit, activate: (View,String)->Unit): View = Theme.column(c).apply {
        addView(Theme.row(c).apply {
            setPadding(Theme.dp(c,24),0,Theme.dp(c,16),0)
            val image = ExtensionViews.image(c,Kind.EXTENSION)
            ExtensionIconLoader.bind(image,record)
            addView(image,LinearLayout.LayoutParams(Theme.dp(c,20),Theme.dp(c,20)).apply { marginEnd=Theme.dp(c,16) })
            val name=ExtensionViews.singleLine(c,record.name).apply {
                minimumHeight=Theme.dp(c,48);gravity=android.view.Gravity.CENTER_VERTICAL
                Theme.clickable(this) { if(record.enabled)activate(this,record.id) else unavailable() }
            }
            addView(name,LinearLayout.LayoutParams(0,-2,1f))
            addView(ExtensionViews.toggle(c,record.enabled,enabled=canEnable || record.enabled) { value ->
                if (value && c is android.app.Activity) ExtensionInstallDialog.enable(c,repository,record)
                else repository.enable(record.id,value)
            }
                .apply { contentDescription="启用 ${record.name}" })
            val button=ExtensionViews.icon(c,Kind.MORE,"更多选项") {}
            button.setOnClickListener { more(button,record.id) };addView(button)
        })
        addView(Theme.row(c).apply {
            minimumHeight=Theme.dp(c,36)
            setPadding(Theme.dp(c,60),Theme.dp(c,5),Theme.dp(c,24),Theme.dp(c,5))
            addView(Theme.text(c,ExtensionAccessPolicy.summary(record,origin),14f).apply {
                setTextColor(Theme.muted(c))
            },LinearLayout.LayoutParams(-2,-2))
            addView(ExtensionViews.image(c,Kind.CHEVRON,16),LinearLayout.LayoutParams(Theme.dp(c,16),Theme.dp(c,16)).apply {
                marginStart=Theme.dp(c,8)
            })
            Theme.clickable(this) { permissions(record.id) }
        })
    }
}

