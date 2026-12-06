package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.view.WindowManager
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.popup.PopupRules
import com.purequark.app.ui.components.SettingsComponents

internal object PopupBlockSettingsDialog {
    fun show(
        activity: Activity,
        parent: AlertDialog,
        settings: ModuleSettings?,
        onChanged: () -> Unit,
        onDismiss: (AlertDialog) -> Unit,
    ): AlertDialog {
        var shade: SettingsComponents.ParentShade? = null
        val dialog = SettingsComponents.show(
            activity,
            title = "弹窗屏蔽",
            subtitle = if (settings == null) "只读预览" else "管理弹窗、引导提示和广告悬浮窗",
            onDismiss = { dismissed ->
                shade?.close()
                shade = null
                onDismiss(dismissed)
            },
        ) { context, colors ->
            val body = SettingsComponents.body(context)
            var selected = settings?.snapshot()?.enabledPopupRules.orEmpty()
            val controls = linkedMapOf<String, SettingsComponents.SwitchControl>()
            var allControl: SettingsComponents.SwitchControl? = null

            fun save(keys: Set<String>, enabled: Boolean): Boolean {
                if (settings?.setPopupOptions(keys, enabled) != true) return false
                selected = settings.snapshot().enabledPopupRules
                controls.forEach { (key, control) -> control.setChecked(key in selected) }
                allControl?.setChecked(PopupRules.keys.all { it in selected })
                onChanged()
                return true
            }

            val enableAll = SettingsComponents.switchControl(
                context, colors,
                title = "全部开启",
                description = "开启或关闭以下所有弹窗屏蔽选项",
                checked = PopupRules.keys.all { it in selected },
                editable = settings != null,
                onSave = { save(PopupRules.keys, it) },
            )
            allControl = enableAll
            body.addView(enableAll.view)
            for (section in PopupBlockSettingsRegistry.Section.entries) {
                val specs = PopupBlockSettingsRegistry.specs.filter { it.section == section }
                if (specs.isEmpty()) continue
                body.addView(SettingsComponents.section(context, section.title, colors))
                for (spec in specs) {
                    val key = spec.rule.key
                    val control = SettingsComponents.switchControl(
                        context, colors,
                        title = spec.title,
                        description = spec.description,
                        checked = key in selected,
                        editable = settings != null,
                        onSave = { save(setOf(key), it) },
                    )
                    controls[key] = control
                    body.addView(control.view)
                }
            }
            body.addView(SettingsComponents.note(
                context,
                if (settings == null) "请在夸克内打开模块设置" else "修改自动保存，重启夸克后生效",
                colors,
            ))
            body
        }
        parent.window?.decorView?.let { root ->
            if (root.isAttachedToWindow) {
                dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                shade = SettingsComponents.ParentShade(root)
            }
        }
        return dialog
    }
}
