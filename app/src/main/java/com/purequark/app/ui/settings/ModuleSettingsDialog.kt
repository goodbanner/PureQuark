package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.os.Looper
import com.purequark.app.config.ModuleSettings
import com.purequark.app.ui.components.SettingsComponents
import com.purequark.app.ui.components.DebugUi
import java.lang.ref.WeakReference

object ModuleSettingsDialog {
    private var active = WeakReference<AlertDialog>(null)
    private var child = WeakReference<AlertDialog>(null)

    fun show(activity: Activity, preview: Boolean) {
        check(Looper.myLooper() == Looper.getMainLooper()) {
            "Dialog must be shown on the main thread"
        }
        if (active.get()?.isShowing == true) return
        val settings = if (preview) null else ModuleSettings.fromHost(activity)
        val dialog = SettingsComponents.show(
            activity,
            title = "模块设置",
            subtitle = if (preview) "PUREQUARK / 只读预览" else "PUREQUARK",
            onDone = if (preview) null else ({ SettingsDebugActions.restart(activity) }),
            onDismiss = { dismissed ->
                if (active.get() === dismissed) {
                    active.clear()
                    DebugUi.closeAll()
                    child.get()?.dismiss()
                    child.clear()
                }
            },
        ) { context, colors ->
            val body = SettingsComponents.body(context)
            body.addView(SettingsComponents.section(context, "内容屏蔽", colors))
            var popupControl: SettingsComponents.SwitchControl? = null
            val popupRow = SettingsComponents.switchControl(
                context, colors,
                title = "弹窗屏蔽",
                description = "管理弹窗、引导提示和广告悬浮窗",
                checked = settings?.snapshot()?.popupBlocking ?: false,
                editable = settings != null,
                onSave = { settings?.setEnabled(ModuleSettings.KEY_POPUP_BLOCKING, it) == true },
                onAction = {
                    val parent = active.get()
                    if (parent?.isShowing == true && child.get()?.isShowing != true) {
                        child = WeakReference(PopupBlockSettingsDialog.show(
                            activity, parent, settings,
                            onChanged = {
                                popupControl?.setChecked(settings?.snapshot()?.popupBlocking == true)
                            },
                            onDismiss = { dismissed ->
                                if (child.get() === dismissed) child.clear()
                            },
                        ))
                    }
                },
            )
            popupControl = popupRow
            body.addView(popupRow.view)
            body.addView(SettingsComponents.section(context, "外观", colors))
            body.addView(ThemeSettingsControl.create(context, colors, settings) {
                val parent = active.get()
                if (parent?.isShowing == true && child.get()?.isShowing != true) {
                    child = WeakReference(ThemeSettingsControl.show(
                        activity, parent, settings,
                        onDismiss = { dismissed ->
                            if (child.get() === dismissed) child.clear()
                        },
                    ))
                }
            })
            body.addView(SettingsComponents.section(context, "拓展功能", colors))
            body.addView(SettingsComponents.switchRow(
                context, colors,
                title = "下载增强",
                description = "启用多线程下载以及外部下载器",
                checked = settings?.snapshot()?.downloadEnhance ?: false,
                editable = settings != null,
                onSave = { settings?.setEnabled(ModuleSettings.KEY_DOWNLOAD_ENHANCE, it) == true },
            ))
            body.addView(SettingsComponents.switchRow(
                context, colors,
                title = "伪装平板设备",
                description = "全局平板判定，可能改变界面布局",
                checked = settings?.snapshot()?.tabletIdentity ?: false,
                editable = settings != null,
                onSave = { settings?.setEnabled(ModuleSettings.KEY_TABLET_IDENTITY, it) == true },
            ))
            body.addView(SettingsComponents.switchRow(
                context, colors,
                title = "解锁视频画质",
                description = "解除客户端对非会员播放选项的限制",
                checked = settings?.snapshot()?.videoOptions ?: false,
                editable = settings != null,
                onSave = { settings?.setEnabled(ModuleSettings.KEY_VIDEO_OPTIONS, it) == true },
            ))
            body.addView(SettingsComponents.switchRow(
                context, colors,
                title = "跳过播放等待",
                description = "跳过播放前的引导等待",
                checked = settings?.snapshot()?.skipVideoGuide ?: false,
                editable = settings != null,
                onSave = { settings?.setEnabled(ModuleSettings.KEY_SKIP_VIDEO_GUIDE, it) == true },
            ))
            body.addView(SettingsComponents.switchRow(
                context, colors,
                title = "双语字幕",
                description = "同时显示两条内嵌字幕",
                checked = settings?.snapshot()?.bilingualSubtitles ?: false,
                editable = settings != null,
                onSave = { settings?.setEnabled(ModuleSettings.KEY_BILINGUAL_SUBTITLES, it) == true },
            ))
            body.addView(SettingsComponents.section(context, "调试", colors))
            DebugSettingsRegistry.addTo(activity,context,body,settings) { active.get() }
            body.addView(SettingsComponents.note(
                context,
                if (preview) "请在夸克内打开模块设置" else "修改自动保存，点击保存并重启后应用",
                colors,
            ))
            body.addView(DebugUi.line(context).apply {
                layoutParams = (layoutParams as android.widget.LinearLayout.LayoutParams).apply {
                    topMargin = DebugUi.dp(context, 8f)
                    bottomMargin = DebugUi.dp(context, 8f)
                }
            })
            body.addView(SettingsAboutSection.create(context, preview) {
                val parent = active.get()
                if (parent?.isShowing == true && child.get()?.isShowing != true) {
                    child = WeakReference(DeviceFingerprintDialog.show(activity, parent) { child.clear() })
                }
            })
            body
        }
        active = WeakReference(dialog)
    }

    fun dismiss() {
        DebugUi.closeAll()
        child.get()?.dismiss()
        child.clear()
        active.get()?.dismiss()
        active.clear()
    }
}
