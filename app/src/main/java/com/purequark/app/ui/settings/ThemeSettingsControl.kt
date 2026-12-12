package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Environment
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.theme.ThemeMode
import com.purequark.app.ui.components.SettingsComponents
import java.io.File

internal object ThemeSettingsControl {
    fun create(
        context: Context,
        colors: SettingsComponents.Colors,
        settings: ModuleSettings?,
        onAction: () -> Unit,
    ): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        addView(SettingsComponents.switchRow(
            context, colors,
            title = "外观模式锁定",
            description = "阻止夸克覆盖所选模式",
            checked = settings?.snapshot()?.themeLocking ?: false,
            editable = settings != null,
            onSave = { settings?.setThemeLocking(it) == true },
            onAction = onAction,
        ))
        if (settings != null) {
            val oldPluginEnabled = runCatching {
                File(Environment.getExternalStorageDirectory(),
                    "Android/media/com.quark.browser/LSPilot/Plugin/quark_theme_guard/.enabled").isFile
            }.getOrDefault(false)
            if (oldPluginEnabled) addView(SettingsComponents.note(
                context, "检测到旧 quark_theme_guard 仍开启，请先在 LSPilot 中停用，否则会互相覆盖。", colors,
            ))
        }
    }

    fun show(
        activity: Activity,
        parent: AlertDialog,
        settings: ModuleSettings?,
        onDismiss: (AlertDialog) -> Unit,
    ): AlertDialog {
        val modes = ThemeMode.entries
        val selected = settings?.snapshot()?.themeMode ?: ThemeMode.SYSTEM
        var shade: SettingsComponents.ParentShade? = null
        val dialog = SettingsComponents.showSingleChoice(
            activity,
            title = "外观模式锁定",
            choices = modes.map { it.title },
            selected = modes.indexOf(selected),
            editable = settings != null,
            onSave = { settings?.setThemeMode(modes[it]) == true },
            onDismiss = { dismissed ->
                shade?.close()
                shade = null
                onDismiss(dismissed)
            },
        )
        parent.window?.decorView?.let { root ->
            if (root.isAttachedToWindow) {
                dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                shade = SettingsComponents.ParentShade(root)
            }
        }
        return dialog
    }
}
