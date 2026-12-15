package com.purequark.app.debug.browser

import android.app.Activity
import android.app.AlertDialog
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import com.purequark.app.ui.components.DebugUi
import com.purequark.app.debug.browser.userscript.UserScriptProbeSession
import com.purequark.app.debug.browser.messaging.MessageProbeSession
import com.purequark.app.debug.browser.messaging.lifecycle.LifecycleSession
import com.purequark.app.debug.browser.messaging.readback.IsolateReadSession
import com.purequark.app.debug.browser.messaging.relay.CrossRelaySession
import java.lang.ref.WeakReference

/** Manual-only temporary entry. Opening settings performs no UC initialization. */
internal object BrowserProbeDialog {
    private var active = WeakReference<AlertDialog>(null)

    fun show(activity: Activity, parent: AlertDialog?) {
        if (active.get()?.isShowing == true || activity.isFinishing || activity.isDestroyed) return
        val context = DebugUi.builder(activity).context
        val body = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(DebugUi.dp(context, 16f), 0, DebugUi.dp(context, 16f), 0)
        }
        val text = DebugUi.text(context,
            "只在新建 UC WebView 中运行本地测试，不访问当前网页。\n" +
                    "检查隔离状态、页面首段脚本前的注入、iframe 与消息回执。\n" +
                    "基础验证不注册脚本；注册验证仅匹配本轮随机本地网址，结束时注销。\n" +
                    "消息验证检查隔离脚本回调、伪造及重放；生命周期验证检查导航、并发、超时与取消。所有验证均不安装篡改猴。", 12f)
        body.addView(ScrollView(context).apply { addView(text) }, LinearLayout.LayoutParams(-1, DebugUi.dp(context, 180f)))
        val start = Button(context).apply { this.text = "开始一轮验证" }
        body.addView(start)
        val register = Button(context).apply { this.text = "验证用户脚本注册与注销" }
        body.addView(register)
        val messages = Button(context).apply { this.text = "验证隔离消息与来源伪造" }
        body.addView(messages)
        val lifecycle = Button(context).apply { this.text = "验证消息生命周期与并发" }
        body.addView(lifecycle)
        val readback = Button(context).apply { this.text = "验证隔离队列原生回调" }
        body.addView(readback)
        val relay = Button(context).apply { this.text = "验证跨域隔离回传与失效" }
        body.addView(relay)
        val viewport = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        body.addView(viewport, LinearLayout.LayoutParams(-1, DebugUi.dp(context, 240f)))
        val session = BrowserProbeSession(activity, viewport) { text.text = it }
        var registration: UserScriptProbeSession? = null
        var registrationText: String? = null
        var messaging: MessageProbeSession? = null
        var lifecycleSession: LifecycleSession? = null
        var readSession: IsolateReadSession? = null
        var relaySession: CrossRelaySession? = null
        val dialog = DebugUi.builder(activity).setTitle("浏览器扩展兼容性诊断")
            .setView(ScrollView(context).apply { addView(body) }).setNegativeButton("关闭", null).setPositiveButton("输出汇总", null).create()
        DebugUi.show(activity, dialog, parent) {
            session.close()
            registration?.close()
            messaging?.close()
            lifecycleSession?.close()
            readSession?.close()
            relaySession?.close()
            if (active.get() === dialog) active.clear()
        }
        active = WeakReference(dialog)
        dialog.window?.setLayout(WindowManager.LayoutParams.MATCH_PARENT,
            (activity.resources.displayMetrics.heightPixels * 0.85f).toInt())
        fun lockButtons() {
            start.isEnabled = false; register.isEnabled = false; messages.isEnabled = false; lifecycle.isEnabled = false; readback.isEnabled = false; relay.isEnabled = false
        }
        start.setOnClickListener { lockButtons(); session.start() }
        register.setOnClickListener {
            lockButtons()
            registration = UserScriptProbeSession(activity, viewport) {
                registrationText = it
                text.text = it
            }.also { it.start() }
        }
        messages.setOnClickListener {
            lockButtons()
            messaging = MessageProbeSession(activity, viewport) {
                registrationText = it; text.text = it
            }.also { it.start() }
        }
        lifecycle.setOnClickListener {
            lockButtons()
            lifecycleSession = LifecycleSession(activity, viewport) {
                registrationText = it; text.text = it
            }.also { it.start() }
        }
        readback.setOnClickListener {
            lockButtons()
            readSession = IsolateReadSession(activity, viewport) {
                registrationText = it; text.text = it
            }.also { it.start() }
        }
        relay.setOnClickListener {
            lockButtons()
            relaySession = CrossRelaySession(activity, viewport) {
                registrationText = it; text.text = it
            }.also { it.start() }
        }
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (registration == null && messaging == null && lifecycleSession == null && readSession == null && relaySession == null) session.finish() else text.text = registrationText
        }
    }
}
