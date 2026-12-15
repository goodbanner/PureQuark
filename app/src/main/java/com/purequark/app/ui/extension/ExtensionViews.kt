package com.purequark.app.ui.extension

import android.content.Context
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import com.purequark.app.ui.extension.ExtensionIconDrawable.Kind
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

internal object ExtensionViews {
    fun icon(c: Context, kind: Kind, label: String, action: () -> Unit): ImageButton = ImageButton(c).apply {
        contentDescription = label; tooltipText = label
        setImageDrawable(ExtensionIconDrawable(kind, Theme.foreground(c)))
        scaleType = ImageView.ScaleType.FIT_CENTER
        setPadding(Theme.dp(c,12),Theme.dp(c,12),Theme.dp(c,12),Theme.dp(c,12))
        Theme.clickable(this, action)
        layoutParams = LinearLayout.LayoutParams(Theme.dp(c,48), Theme.dp(c,48))
    }
    fun image(c: Context, kind: Kind, size: Int = 20): ImageView = ImageView(c).apply {
        setImageDrawable(ExtensionIconDrawable(kind, Theme.foreground(c)))
        scaleType = ImageView.ScaleType.FIT_CENTER
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        layoutParams = LinearLayout.LayoutParams(Theme.dp(c,size), Theme.dp(c,size))
    }
    fun action(c: Context, label: String, kind: Kind? = null, action: () -> Unit): View = Theme.row(c).apply {
        if (kind != null) addView(image(c,kind), LinearLayout.LayoutParams(Theme.dp(c,20),Theme.dp(c,20)).apply {
            marginEnd = Theme.dp(c,24)
        })
        addView(Theme.text(c,label),LinearLayout.LayoutParams(0,-2,1f))
        Theme.clickable(this, action)
    }
    fun toggle(c: Context, checked: Boolean, enabled: Boolean = true, action: (Boolean) -> Unit): View =
        ExtensionToggle(c, checked, enabled, action)
    fun title(c: Context, label: String, close: () -> Unit): View = Theme.row(c).apply {
        setPadding(Theme.dp(c,24),Theme.dp(c,10),Theme.dp(c,16),Theme.dp(c,4))
        addView(Theme.text(c,label,18f,true),LinearLayout.LayoutParams(0,-2,1f))
        addView(icon(c,Kind.CLOSE,"关闭",close))
    }
    fun note(c: Context, value: String): View = Theme.text(c,value,14f).apply {
        setTextColor(Theme.muted(c)); gravity = Gravity.CENTER_VERTICAL
        setPadding(Theme.dp(c,24),Theme.dp(c,8),Theme.dp(c,24),Theme.dp(c,8))
    }
    fun singleLine(c: Context, value: String) = Theme.text(c,value,14f).apply {
        maxLines = 1; ellipsize = TextUtils.TruncateAt.END
    }
}

