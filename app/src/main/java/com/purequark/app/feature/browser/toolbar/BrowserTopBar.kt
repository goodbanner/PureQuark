package com.purequark.app.feature.browser.toolbar

import android.content.Context
import android.view.Gravity
import android.view.View
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.HorizontalScrollView
import androidx.core.view.isVisible
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.ui.extension.ExtensionIconDrawable
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

@android.annotation.SuppressLint("ViewConstructor") // This toolbar is attached programmatically to a validated host window.
internal class BrowserTopBar(context: Context, openPanel: (View) -> Unit, openMenu: (View) -> Unit,
                             private val openAction:(View,String)->Unit, private val bindIcon:(ImageButton,ExtensionRecord)->Unit) : LinearLayout(context) {
    private val buttons=mutableListOf<Pair<ImageButton,ExtensionIconDrawable.Kind>>()
    private val extension = button("扩展程序", ExtensionIconDrawable.Kind.EXTENSION, openPanel)
    private val actions = LinearLayout(context).apply { orientation=HORIZONTAL }
    private val actionScroll = HorizontalScrollView(context).apply { isHorizontalScrollBarEnabled=false;addView(actions) }
    private val actionButtons=linkedMapOf<String,ImageButton>()
    init {
        orientation = HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = Theme.dp(context, 48)
        setBackgroundColor(Theme.surface(context))
        // Keep the left region available for a future URL display.
        addView(View(context), LayoutParams(0, 1, 1f))
        addView(actionScroll,LayoutParams(-2,Theme.dp(context,48)))
        addView(extension, LayoutParams(Theme.dp(context,48), Theme.dp(context,48)))
        addView(button("菜单", ExtensionIconDrawable.Kind.MENU, openMenu),
            LayoutParams(Theme.dp(context,48), Theme.dp(context,48)))
    }
    fun render(state: ExtensionUiState) {
        extension.visibility = if (state.menuPinned) VISIBLE else GONE
        val pinned=if(state.developerMode)state.extensions.filter { it.pinned&&it.enabled&&it.packageGeneration!=null } else emptyList()
        val ids=pinned.map { it.id }.toSet()
        actionButtons.keys.filter { it !in ids }.toList().forEach { id -> actions.removeView(actionButtons.remove(id)) }
        pinned.forEach { record ->
            val view=actionButtons.getOrPut(record.id) { ImageButton(context).apply {
                contentDescription=record.name;tooltipText=record.name
                setImageDrawable(ExtensionIconDrawable(ExtensionIconDrawable.Kind.EXTENSION,Theme.foreground(context)))
                setPadding(Theme.dp(context,12),Theme.dp(context,12),Theme.dp(context,12),Theme.dp(context,12))
                Theme.clickable(this) { openAction(this,record.id) }
                actions.addView(this,LayoutParams(Theme.dp(context,48),Theme.dp(context,48)))
            } }
            bindIcon(view,record)
        }
    }
    override fun onMeasure(widthMeasureSpec:Int,heightMeasureSpec:Int) {
        val available=MeasureSpec.getSize(widthMeasureSpec)-Theme.dp(context,if(extension.isVisible)144 else 96)
        val actionWidth=minOf(actions.childCount*Theme.dp(context,48),available.coerceAtLeast(0))
        actionScroll.layoutParams.width=actionWidth
        super.onMeasure(widthMeasureSpec,heightMeasureSpec)
    }
    fun refreshTheme(){
        setBackgroundColor(Theme.surface(context))
        buttons.forEach { (view,kind)->view.setImageDrawable(ExtensionIconDrawable(kind,Theme.foreground(context))) }
    }
    private fun button(label: String, kind: ExtensionIconDrawable.Kind, action: (View) -> Unit): ImageButton =
        ImageButton(context).apply {
            buttons += this to kind
            contentDescription = label; tooltipText = label
            setImageDrawable(ExtensionIconDrawable(kind, Theme.foreground(context)))
            setPadding(Theme.dp(context,12),Theme.dp(context,12),Theme.dp(context,12),Theme.dp(context,12))
            Theme.clickable(this) { action(this) }
        }
}
