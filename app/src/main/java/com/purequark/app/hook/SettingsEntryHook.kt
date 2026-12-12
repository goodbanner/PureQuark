package com.purequark.app.hook

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.Bundle
import android.util.Log
import com.purequark.app.ui.settings.ModuleSettingsDialog
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference

internal class SettingsEntryHook(private val module: ModuleMain) {
    private val handler = Handler(Looper.getMainLooper())
    private var pending = WeakReference<Activity>(null)
    private var launchRequested = false

    fun install() {
        val create = Instrumentation::class.java.getDeclaredMethod(
            "callActivityOnCreate", Activity::class.java, Bundle::class.java,
        )
        module.hook(create).setId("purequark.settings.create")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val activity = chain.getArg(0) as Activity
                if (requested(activity.intent)) {
                    launchRequested = true
                    activity.intent.removeExtra(EXTRA_OPEN)
                }
                chain.proceed()
            }
        val resume = Instrumentation::class.java.getDeclaredMethod("callActivityOnResume", Activity::class.java)
        module.hook(resume).setId("purequark.settings.resume")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val result = chain.proceed()
                val activity = chain.getArg(0) as Activity
                if (launchRequested || requested(activity.intent) || pending.get() === activity) open(activity)
                result
            }
        val intent = Instrumentation::class.java.getDeclaredMethod(
            "callActivityOnNewIntent", Activity::class.java, Intent::class.java,
        )
        module.hook(intent).setId("purequark.settings.intent")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val activity = chain.getArg(0) as Activity
                val incoming = chain.getArg(1) as Intent
                val requested = requested(incoming)
                if (requested) {
                    incoming.removeExtra(EXTRA_OPEN)
                    pending = WeakReference(activity)
                    launchRequested = true
                }
                val result = chain.proceed()
                if (requested) handler.post { open(activity) }
                result
            }
    }

    private fun requested(intent: Intent?): Boolean = intent?.getBooleanExtra(EXTRA_OPEN, false) == true

    private fun open(activity: Activity) {
        if (activity.packageName != ModuleMain.HOST || activity.isFinishing || activity.isDestroyed) return
        handler.postDelayed({
            runCatching {
                if (!activity.isFinishing && !activity.isDestroyed &&
                    activity.window?.decorView?.isAttachedToWindow == true
                ) {
                    ModuleSettingsDialog.show(activity, false)
                    activity.intent?.removeExtra(EXTRA_OPEN)
                    pending.clear()
                    launchRequested = false
                }
            }.onFailure { module.record(Log.WARN, ModuleMain.TAG, "SETTINGS_ENTRY_FAILED", it) }
        }, 250)
    }

    companion object {
        const val EXTRA_OPEN = "com.purequark.app.OPEN_SETTINGS"
    }
}
