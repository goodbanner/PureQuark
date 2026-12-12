package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.*
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.config.ModuleSettings
import com.purequark.app.debug.ModuleLog
import com.purequark.app.ui.components.DebugUi
import java.util.concurrent.Executors
import kotlin.system.exitProcess

internal object SettingsDebugActions {
    private val io=Executors.newSingleThreadExecutor { r->Thread(r,"PureQuark-DebugIO").apply { isDaemon=true } }
    private val main=Handler(Looper.getMainLooper())
    fun work(activity:Activity, action:()->String, errorMessage:String="操作失败，请重试", after:((String)->Unit)?=null) {
        io.execute {
            val message=try { action() } catch(_:Exception) { errorMessage }
            main.post {
                if(!activity.isFinishing&&!activity.isDestroyed){
                    if(message.isNotEmpty())Toast.makeText(activity,message,Toast.LENGTH_LONG).show()
                    after?.invoke(message)
                }
            }
        }
    }
    fun scan(activity:Activity) {
        Toast.makeText(activity,if(DexScanRuntime.scan())"DexKit 扫描已开始" else "扫描正在执行，完成后将继续全量重扫",Toast.LENGTH_SHORT).show()
    }
    fun copyLogPath(c:Context) {
        val message=try {
            checkNotNull(c.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager).setPrimaryClip(
                ClipData.newPlainText("日志路径",ModuleLog.path(c)))
            "日志路径已复制"
        } catch(_:Exception) { "日志路径复制失败" }
        Toast.makeText(c,message,Toast.LENGTH_SHORT).show()
    }
    fun clearLogs(activity:Activity,parent:AlertDialog?) {
        val dialog=DebugUi.builder(activity).setTitle("清理日志")
            .setMessage("将删除 APP 缓存目录中的模块日志文件。\n\n${ModuleLog.path(activity)}")
            .setNegativeButton("取消",null).setPositiveButton("确认"){_,_->
                work(activity,{
                    val failed=ModuleLog.files().clear()
                    if(failed==0)"日志已清理" else "$failed 个日志文件未能清理"
                })
            }.create()
        DebugUi.show(activity,dialog,parent)
    }
    fun reset(activity:Activity,parent:AlertDialog?,settings:ModuleSettings) {
        val dialog=DebugUi.builder(activity).setTitle("重置模块设置")
            .setMessage("将清空 PureQuark 模块配置并恢复默认选项。确认后将重启夸克。")
            .setNegativeButton("取消",null).setPositiveButton("确认"){_,_->
                work(activity,{
                    if(settings.replace(emptyMap()))"模块设置已重置，正在重启夸克" else "模块设置重置失败"
                }) { result -> if(result.startsWith("模块设置已重置")) restart(activity) }
            }.create()
        DebugUi.show(activity,dialog,parent)
    }
    fun restart(activity:Activity) {
        io.execute {
            try { ModuleLog.files().awaitIdle() } catch (_:Exception) { /* Logging is optional. */ }
            main.post {
                try {
                    val launch=checkNotNull(activity.packageManager.getLaunchIntentForPackage(activity.packageName))
                    launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_NEW_TASK)
                    activity.startActivity(launch)
                    main.postDelayed({exitProcess(0)},200)
                } catch(_:Exception) {
                    Toast.makeText(activity,"无法重启夸克，请手动重启",Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}
