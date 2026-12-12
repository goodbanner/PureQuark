package com.purequark.app.ui.settings

import android.app.Activity
import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.*
import com.purequark.app.R
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.ui.components.DebugUi
import com.purequark.app.ui.components.SettingsComponents
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

internal object DexKitStatusDialog {
    fun show(activity: Activity, parent: AlertDialog?, details: Boolean = false) {
        val builder = DebugUi.builder(activity)
        val c = builder.context
        val padding = DebugUi.dp(c,24f)
        val summary = DebugUi.text(c,"",14f,true).apply { setTextColor(SettingsComponents.colors(c).accent) }
        val root = LinearLayout(c).apply {
            orientation=LinearLayout.VERTICAL
            setPadding(padding,DebugUi.dp(c,16f),padding,DebugUi.dp(c,8f))
        }
        val content = LinearLayout(c).apply {
            orientation=LinearLayout.VERTICAL
            addView(summary,LinearLayout.LayoutParams(-1,-2).apply {
                setMargins(padding,DebugUi.dp(c,8f),padding,DebugUi.dp(c,18f))
            })
            addView(DebugUi.line(c).apply { layoutParams=LinearLayout.LayoutParams(-1,DebugUi.dp(c,1f).coerceAtLeast(1)).apply {
                setMargins(padding,0,padding,0)
            } })
            addView(ScrollView(c).apply { isFillViewport=false;addView(root) },LinearLayout.LayoutParams(-1,-2,1f))
        }
        root.addView(DebugUi.text(c,"各项独立于功能开关自动预解析。成功仅表示目标定位通过，功能是否启用以对应开关为准。",11.5f).apply {
            setTextColor(DebugUi.muted(c));setPadding(0,0,0,DebugUi.dp(c,12f))
        })
        data class Row(val title: TextView, val state: TextView, val body: TextView)
        val rows = linkedMapOf<String,Row>()
        var copyText = ""
        var deferred = false
        fun refresh() {
            deferred = false
            val statuses = DexScanRuntime.statuses()
            summary.text = DebugUi.string(c, R.string.debug_dexkit_summary, DexScanRuntime.summary())
            fun entry(item: DexScanRuntime.Status, index: Int): String = buildString {
                val updated = if(item.updatedAt>0) SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS",Locale.US).format(Date(item.updatedAt)) else "-"
                append("[").append(updated).append("] DexKit target #").append(index+1)
                    .append("\nid=").append(item.id).append("\n功能=").append(item.feature)
                    .append("\n目标=").append(item.target).append("\n状态=").append(state(item.state))
                    .append(" (").append(item.state).append(")\n记录=").append(item.detail.ifBlank { "-" })
            }
            copyText = "DexKit 解析\n${summary.text}\n\n" + statuses.mapIndexed { index,item -> entry(item,index) }.joinToString("\n\n")
            for((index,item) in statuses.withIndex()) {
                val row=rows.getOrPut(item.id) {
                    if(rows.isNotEmpty()) root.addView(DebugUi.line(c))
                    val title=DebugUi.text(c,item.feature,14f,true)
                    val state=DebugUi.text(c,"",13f,true).apply { setPadding(DebugUi.dp(c,12f),0,0,0) }
                    val body=DebugUi.text(c,"",if(details)12f else 13f).apply {
                        setTextColor(SettingsComponents.colors(c).secondary)
                        setPadding(0,DebugUi.dp(c,6f),0,0)
                        if(details){typeface=Typeface.MONOSPACE;setTextIsSelectable(true);setHorizontallyScrolling(true)}
                    }
                    root.addView(LinearLayout(c).apply {
                        orientation=LinearLayout.HORIZONTAL;gravity=Gravity.TOP
                        addView(title,LinearLayout.LayoutParams(0,-2,1f));addView(state)
                    })
                    if(details) root.addView(HorizontalScrollView(c).apply { addView(body) }) else root.addView(body)
                    Row(title,state,body)
                }
                if(row.body.hasSelection()) { deferred = true; continue }
                row.state.text=state(item.state)
                row.state.setTextColor(when(item.state){
                    "error","not_found","environment_error" -> if(DebugUi.night(c))0xffff6b6f.toInt() else 0xffd53f43.toInt()
                    "scanning" -> if(DebugUi.night(c))0xfff2b06b.toInt() else 0xffe08a3c.toInt()
                    "success" -> SettingsComponents.colors(c).accent
                    else -> DebugUi.muted(c)
                })
                row.body.text=if(details) entry(item,index)
                else "ID：${item.id}\n目标：${item.target}" + if(item.detail.isBlank())"" else "\n记录：${item.detail}"
            }
        }
        refresh()
        val window=builder.setTitle(if(details)"DexKit 解析详情" else "DexKit 解析").setView(content)
            .setNegativeButton(if(details)"复制" else "查看详情",null).setPositiveButton("完成",null).create()
        val handler=Handler(Looper.getMainLooper())
        val update=object:Runnable {
            override fun run(){ if(window.isShowing){
                refresh()
                if(deferred || DexScanRuntime.running || DexScanRuntime.statuses().any { it.state in setOf("pending","scanning") })
                    handler.postDelayed(this,1000)
            } }
        }
        DebugUi.show(activity,window,parent){handler.removeCallbacks(update)}
        window.getButton(AlertDialog.BUTTON_NEGATIVE).setOnClickListener {
            if(details) {
                (c.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("DexKit 解析详情",copyText))
                Toast.makeText(c,"已复制",Toast.LENGTH_SHORT).show()
            } else show(activity,window,true)
        }
        handler.postDelayed(update,1000)
    }
    private fun state(value:String):String=when(value){
        "success"->"成功";"not_found"->"未找到";"error"->"失败";"environment_error"->"环境异常";"scanning"->"扫描中";else->"待解析"
    }
}
