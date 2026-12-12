package com.purequark.app.ui.settings

import android.app.Activity
import android.content.Intent
import android.util.Log
import com.purequark.app.config.ModuleSettings
import com.purequark.app.config.SettingsBackupCodec
import com.purequark.app.debug.ModuleLog
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.components.DebugUi
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.WeakHashMap

/** SAF round trips are scoped to the requesting Activity and its outstanding request. */
internal object ModuleSettingsBackupActions {
    enum class Kind { LOGS, EXPORT_SETTINGS, IMPORT_SETTINGS }
    private data class Pending(val code:Int,val kind:Kind)
    private var module:ModuleMain?=null
    private val pending=WeakHashMap<Activity,Pending>()
    private val hooks=mutableMapOf<Method,XposedInterface.HookHandle>()
    private var nextCode=0x6d30
    fun bind(value:ModuleMain){module=value}
    fun exportLogs(activity:Activity) {
        var available=false
        SettingsDebugActions.work(activity,{
            available=ModuleLog.files().hasLogs()
            if(available) "" else "暂无日志，请开启详细日志并使用夸克后再导出"
        }) { if(available)launch(activity,Kind.LOGS) }
    }
    @Synchronized fun launch(activity:Activity,kind:Kind) {
        if(pending.containsKey(activity))return
        try {
            var owner:Class<*>?=activity.javaClass
            var result:Method?=null
            while(owner!=null && result==null){
                result=runCatching { owner.getDeclaredMethod("onActivityResult",Int::class.javaPrimitiveType,Int::class.javaPrimitiveType,Intent::class.java) }.getOrNull()
                owner=owner.superclass
            }
            val method=checkNotNull(result).apply { isAccessible=true }
            if(method !in hooks) hooks[method]=checkNotNull(module).hook(method).setId("purequark.debug.result.${hooks.size}")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain->
                    val host=chain.thisObject as? Activity
                    val code=chain.getArg(0) as Int
                    val own= synchronized(this) {
                        if(host!=null && pending[host]?.code==code)pending.remove(host) else null
                    }
                    if(host==null||own==null)chain.proceed() else {
                        if(chain.getArg(1)==Activity.RESULT_OK) {
                            val data=chain.getArg(2) as? Intent
                            data?.data?.let { uri->complete(host,own.kind,uri) }
                        }
                        null
                    }
                }
            val code=nextCode++
            if(nextCode>0x7dff)nextCode=0x6d30
            val importing=kind==Kind.IMPORT_SETTINGS
            val intent=Intent(if(importing)Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT).apply {
                addCategory(Intent.CATEGORY_OPENABLE)
                type=if(kind==Kind.LOGS)"application/zip" else "application/json"
                addFlags(if(importing)Intent.FLAG_GRANT_READ_URI_PERMISSION else Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                if(importing)putExtra(Intent.EXTRA_MIME_TYPES,arrayOf("application/json","text/json","text/plain","application/octet-stream"))
                else {
                    val stamp=SimpleDateFormat("yyyyMMdd-HHmmss",Locale.US).format(Date())
                    putExtra(Intent.EXTRA_TITLE,if(kind==Kind.LOGS)"PureQuark-logs-$stamp.zip" else "PureQuark-settings-$stamp.json")
                }
            }
            pending[activity]=Pending(code,kind)
            @Suppress("DEPRECATION")
            activity.startActivityForResult(intent,code)
        } catch(error:Exception) {
            pending.remove(activity)
            module?.record(Log.WARN,ModuleMain.TAG,"DEBUG_PICKER_FAILED",error)
            android.widget.Toast.makeText(activity,"无法打开文件选择器",android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private fun complete(activity:Activity,kind:Kind,uri:android.net.Uri) {
        val app=activity.applicationContext
        val settings=ModuleSettings.fromHost(app)
        if(kind==Kind.IMPORT_SETTINGS){
            var preview:SettingsBackupCodec.Preview?=null
            SettingsDebugActions.work(activity,{
                app.contentResolver.openInputStream(uri).use { input->preview=SettingsBackupCodec.read(checkNotNull(input)) }
                "备份读取完成"
            },errorMessage="无法导入，请确认备份格式、读取权限及文件大小（最大 1 MiB）。原设置未修改") {
                val candidate=preview ?: return@work
                val dialog=DebugUi.builder(activity).setTitle("导入设置")
                    .setMessage("来源：${candidate.source}\n可恢复：${candidate.values.size} 项\n跳过：${candidate.skipped} 项\n\n将替换当前模块设置，备份中未包含的项目恢复默认。")
                    .setNegativeButton("取消",null).setPositiveButton("确认"){_,_->
                        SettingsDebugActions.work(activity,{
                            if(settings.replace(candidate.values))"设置已导入，重启夸克后生效" else "模块设置保存失败"
                        }) { result->if(result.startsWith("设置已导入")){ModuleSettingsDialog.dismiss();ModuleSettingsDialog.show(activity,false)} }
                    }.create()
                DebugUi.show(activity,dialog)
            }
        } else SettingsDebugActions.work(activity,{
            app.contentResolver.openOutputStream(uri,"wt").use { output->
                val stream=checkNotNull(output)
                if(kind==Kind.LOGS)ModuleLog.files().export(stream)
                else {
                    @Suppress("DEPRECATION")
                    val version=app.packageManager.getPackageArchiveInfo(checkNotNull(module).moduleApplicationInfo.sourceDir,0)?.versionName ?: "unknown"
                    SettingsBackupCodec.write(settings.exportValues(),version,stream)
                }
            }
            if(kind==Kind.LOGS)"日志已导出" else "模块设置已导出"
        })
    }
}
