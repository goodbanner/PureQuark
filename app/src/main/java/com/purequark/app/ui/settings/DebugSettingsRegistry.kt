package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.LinearLayout
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.config.ModuleSettings
import com.purequark.app.debug.ModuleLog
import com.purequark.app.debug.browser.BrowserProbeDialog
import com.purequark.app.ui.components.DebugUi

internal object DebugSettingsRegistry {
    fun addTo(activity:Activity,context:Context,body:LinearLayout,settings:ModuleSettings?,parent:()->AlertDialog?) {
        val enabled=settings!=null
        val badge=DebugUi.badge(context,"解析状态: ${DexScanRuntime.summary()}") {
            if(enabled)DexKitStatusDialog.show(activity,parent())
        }.apply { isEnabled=enabled }
        val dex=DebugUi.row(context,"DexKit 解析","独立于功能开关，后台预解析全部目标；更新后重建缓存，也可手动全量解析",badge)
        body.addView(dex)
        val handler=Handler(Looper.getMainLooper())
        val refresh=object:Runnable {
            override fun run(){
                if(!dex.isAttachedToWindow)return
                DebugUi.setBadgeValue(badge,"解析状态: ${DexScanRuntime.summary()}")
                if(DexScanRuntime.running || DexScanRuntime.statuses().any { it.state in setOf("pending","scanning") })
                    handler.postDelayed(this,1000)
            }
        }
        dex.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View){handler.post(refresh)}
            override fun onViewDetachedFromWindow(v:View){handler.removeCallbacks(refresh)}
        })
        DebugUi.action(dex,DebugUi.Icon.SCAN,"开始 DexKit 解析",enabled){
            SettingsDebugActions.scan(activity)
            handler.removeCallbacks(refresh)
            handler.post(refresh)
        }
        val detail=DebugUi.row(context,"输出详细日志",if(enabled)
            "输出更详细的 Hook 调试日志，日志通常位于宿主应用缓存目录下：\n${ModuleLog.path(context)}"
        else "输出更详细的 Hook 调试日志")
        DebugUi.toggle(detail,settings?.snapshot()?.detailedLogging==true,enabled){
            settings?.setEnabled(ModuleSettings.KEY_DETAILED_LOGGING,it)==true
        }
        if(enabled)detail.setOnLongClickListener {SettingsDebugActions.copyLogPath(context);true}
        body.addView(detail)
        val browserProbe=DebugUi.row(context,"浏览器扩展兼容性诊断","临时测试 UC 隔离环境、注入时机、iframe 与消息回执")
        DebugUi.action(browserProbe,DebugUi.Icon.SCAN,"打开兼容性诊断",enabled){
            BrowserProbeDialog.show(activity,parent())
        }
        body.addView(browserProbe)
        val logs=DebugUi.row(context,"管理日志","导出或清理当前保存的详细日志")
        DebugUi.action(logs,DebugUi.Icon.EXPORT,"导出日志",enabled){ModuleSettingsBackupActions.exportLogs(activity)}
        DebugUi.action(logs,DebugUi.Icon.DELETE,"清理日志",enabled){SettingsDebugActions.clearLogs(activity,parent())}
        body.addView(logs)
        val backup=DebugUi.row(context,"管理模块设置","导出或导入模块设置")
        DebugUi.action(backup,DebugUi.Icon.EXPORT,"导出设置",enabled){ModuleSettingsBackupActions.launch(activity,ModuleSettingsBackupActions.Kind.EXPORT_SETTINGS)}
        DebugUi.action(backup,DebugUi.Icon.IMPORT,"导入设置",enabled){ModuleSettingsBackupActions.launch(activity,ModuleSettingsBackupActions.Kind.IMPORT_SETTINGS)}
        body.addView(backup)
        val reset=DebugUi.row(context,"重置模块设置","清空模块保存的配置并恢复默认选项，确认后将重启夸克")
        DebugUi.action(reset,DebugUi.Icon.RESET,"重置模块设置",enabled){settings?.let {SettingsDebugActions.reset(activity,parent(),it)}}
        body.addView(reset)
    }
}
