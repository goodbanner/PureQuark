package com.purequark.app.hook

import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Instrumentation
import android.content.Context
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface

internal class HostStartup(
    private val module: ModuleMain,
    private val configure: (Context) -> Unit,
) {
    private val gate = StartupGate(ModuleMain.HOST)

    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    fun install() {
        val applicationCreate = Instrumentation::class.java.getDeclaredMethod(
            "callApplicationOnCreate", Application::class.java,
        )
        module.hook(applicationCreate).setId("purequark.startup.application")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                start(chain.getArg(0) as Application, "application_on_create")
                chain.proceed()
            }
        val activityCreate = Instrumentation::class.java.getDeclaredMethod(
            "callActivityOnCreate", Activity::class.java, Bundle::class.java,
        )
        module.hook(activityCreate).setId("purequark.startup.activity_fallback")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                start((chain.getArg(0) as Activity).application, "activity_fallback")
                chain.proceed()
            }
        module.record(Log.INFO, ModuleMain.TAG, "HOST_STARTUP_ARMED revision=2")
        try {
            val activityThread = Class.forName("android.app.ActivityThread")
            val current = activityThread.getDeclaredMethod("currentApplication").invoke(null) as? Application
            if (current != null && current.baseContext != null) start(current, "existing_application")
        } catch (error: Throwable) {
            module.record(Log.INFO, ModuleMain.TAG, "HOST_STARTUP_AWAIT_APPLICATION type=${error.javaClass.simpleName}")
        }
    }

    private fun start(context: Context, phase: String) {
        if (!gate.claim(context.packageName)) return
        status = "已开始初始化：$phase"
        module.record(Log.INFO, ModuleMain.TAG, "HOST_STARTUP_CONFIG phase=$phase")
        try {
            configure(context)
            status = "启动配置已执行：$phase"
            module.record(Log.INFO, ModuleMain.TAG, "HOST_STARTUP_DONE phase=$phase")
        } catch (error: Throwable) {
            status = "启动配置失败：${error.javaClass.simpleName}"
            module.record(Log.ERROR, ModuleMain.TAG, "HOST_STARTUP_FAILED phase=$phase", error)
        }
    }

    companion object {
        @Volatile var status = "正在等待 Application 初始化"
            private set
    }
}
