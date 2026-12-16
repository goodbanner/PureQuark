package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.purequark.app.ui.components.DebugUi
import com.purequark.app.ui.components.SettingsComponents

internal object DeviceFingerprintDialog {
    fun show(activity: Activity, parent: AlertDialog, onDismiss: () -> Unit): AlertDialog {
        val builder = DebugUi.builder(activity)
        val context = builder.context
        val density = context.resources.displayMetrics.density
        val padding = DebugUi.dp(context, 24f)
        val colors = SettingsComponents.colors(context)
        val publicJson = DeviceFingerprintInfo.json(context, includeSensitive = false)
        var currentJson = publicJson
        var privateJson: String? = null
        var privateVisible = false
        val warning = DebugUi.text(context, "注意个人隐私，请勿随意分享此界面信息", 13f, bold = true).apply {
            setTextColor(if (DebugUi.night(context)) 0xfff2b06b.toInt() else 0xffe08a3c.toInt())
            setLineSpacing(1.5f * density, 1f)
            visibility = View.GONE
        }
        val content = TextView(context).apply {
            text = publicJson
            textSize = 12.5f
            typeface = Typeface.MONOSPACE
            setTextColor(colors.primary)
            setTextIsSelectable(true)
            includeFontPadding = true
            setLineSpacing(1.5f * density, 1f)
            setPadding(padding, DebugUi.dp(context, 14f), padding, DebugUi.dp(context, 8f))
        }
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(warning, LinearLayout.LayoutParams(-1, -2).apply {
                setMargins(padding, DebugUi.dp(context, 2f), padding, DebugUi.dp(context, 14f))
            })
            addView(View(context).apply { setBackgroundColor(DebugUi.divider(context)) },
                LinearLayout.LayoutParams(-1, density.toInt().coerceAtLeast(1)).apply {
                    setMargins(padding, 0, padding, 0)
                })
            addView(ScrollView(context).apply {
                isFillViewport = false
                overScrollMode = View.OVER_SCROLL_IF_CONTENT_SCROLLS
                clipToPadding = false
                addView(content, LinearLayout.LayoutParams(-1, -2))
            }, LinearLayout.LayoutParams(-1, -2, 1f))
        }
        val dialog = builder.setTitle("设备指纹").setView(root)
            .setNegativeButton("复制", null)
            .setNeutralButton("显示敏感信息", null)
            .setPositiveButton("完成", null).create()
        DebugUi.show(activity, dialog, parent, onDismiss)
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener { copy(context, currentJson) }
        dialog.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { button ->
            privateVisible = !privateVisible
            currentJson = if (privateVisible) privateJson ?: DeviceFingerprintInfo.json(context, includeSensitive = true)
                .also { privateJson = it } else publicJson
            content.text = currentJson
            warning.visibility = if (privateVisible) View.VISIBLE else View.GONE
            (button as TextView).text = if (privateVisible) "隐藏敏感信息" else "显示敏感信息"
        }
        return dialog
    }

    fun copy(context: Context, text: String) {
        val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText("设备指纹", text))
        Toast.makeText(context, "已复制", Toast.LENGTH_SHORT).show()
    }
}
