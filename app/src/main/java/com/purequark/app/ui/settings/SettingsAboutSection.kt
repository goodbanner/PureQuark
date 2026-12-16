package com.purequark.app.ui.settings

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.graphics.text.LineBreaker
import android.text.Layout
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.edit
import androidx.core.net.toUri
import com.purequark.app.ui.components.DebugUi
import com.purequark.app.ui.components.SettingsComponents

internal object SettingsAboutSection {
    private const val SHOW_DEVICE_ID = "show_device_fingerprint"

    @SuppressLint("InlinedApi")
    fun create(context: Context, preview: Boolean, showDetails: () -> Unit): View {
        val colors = SettingsComponents.colors(context)
        val preferences = context.getSharedPreferences("purequark_settings_ui", Context.MODE_PRIVATE)
        var showDeviceId = !preview && preferences.getBoolean(SHOW_DEVICE_ID, false)
        val root = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, DebugUi.dp(context, 20f))
            addView(View(context), LinearLayout.LayoutParams(-1, DebugUi.dp(context, 12f)))
            addView(DebugUi.text(context, "关于", 12.5f, bold = true).apply {
                setTextIsSelectable(true)
                letterSpacing = .04f
                setTextColor(colors.accent)
                setPadding(0, DebugUi.dp(context, 14f), 0, DebugUi.dp(context, 7f))
            })
        }
        val device = item(context, "设备指纹")
        val header = device.getChildAt(0) as LinearLayout
        val description = description(context, "").apply {
            breakStrategy = LineBreaker.BREAK_STRATEGY_SIMPLE
            hyphenationFrequency = Layout.HYPHENATION_FREQUENCY_NONE
            setLineSpacing(2 * context.resources.displayMetrics.density, 1f)
            setOnLongClickListener {
                if (!showDeviceId) false else {
                    DeviceFingerprintDialog.copy(context, DeviceFingerprintInfo.sensitiveSummary(context))
                    true
                }
            }
        }
        val details = DebugUi.badge(context, "查看详情", showDetails)
        lateinit var toggle: TextView
        fun refresh() {
            description.text = if (showDeviceId) DeviceFingerprintInfo.sensitiveSummary(context).replace(": ", "\n") else ""
            description.visibility = if (showDeviceId) View.VISIBLE else View.GONE
            toggle.text = if (showDeviceId) "隐藏设备ID" else "显示设备ID"
        }
        toggle = DebugUi.badge(context, "显示设备ID") {
            showDeviceId = !showDeviceId
            if (!preview) preferences.edit { putBoolean(SHOW_DEVICE_ID, showDeviceId) }
            refresh()
        }
        for (badge in listOf(details, toggle)) header.addView(badge, LinearLayout.LayoutParams(-2, -2).apply {
            leftMargin = DebugUi.dp(context, 8f)
        })
        device.addView(description)
        refresh()
        root.addView(device)
        root.addView(item(context, "版本").apply {
            addView(description(context, SettingsAboutInfo.versions(context).summary()))
        })
        root.addView(item(context, "仓库").apply {
            minimumHeight = DebugUi.dp(context, 48f)
            setOnClickListener { open(context, SettingsAboutInfo.REPOSITORY) }
            addView(link(context, SettingsAboutInfo.REPOSITORY, SettingsAboutInfo.REPOSITORY))
        })
        root.addView(item(context, "作者").apply {
            SettingsAboutInfo.authors.forEach { author -> addView(link(context, author, "https://github.com/$author")) }
        })
        return root
    }

    private fun item(context: Context, title: String): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(0, DebugUi.dp(context, 8f), 0, DebugUi.dp(context, 8f))
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(DebugUi.text(context, title, 14.5f, bold = true).apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            })
        })
    }

    private fun description(context: Context, value: String): TextView = DebugUi.text(context, value, 13f).apply {
        setTextColor(SettingsComponents.colors(context).secondary)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPadding(0, DebugUi.dp(context, 3f), 0, 0)
    }

    private fun link(context: Context, label: String, url: String): TextView = description(context, label).apply {
        setTextColor(SettingsComponents.colors(context).accent)
        setOnClickListener { open(context, url) }
    }

    private fun open(context: Context, url: String) {
        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            .onFailure { Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show() }
    }
}
