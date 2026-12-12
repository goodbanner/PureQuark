package com.purequark.app.debug

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import android.util.Log
import com.purequark.app.config.ModuleSettings
import java.io.File

internal object ModuleLog {
    @Volatile var detailed = false
        private set
    @Volatile private var writer: HookFileLogger? = null
    private val pending = java.util.ArrayDeque<Pair<Int,String>>()
    @Suppress("unused") // Strong reference: Android stores preference listeners weakly.
    private var unbind: (() -> Unit)? = null

    @Synchronized fun initialize(context: Context, moduleInfo: ApplicationInfo) {
        if (writer != null) return
        val app = context.applicationContext ?: context
        @Suppress("DEPRECATION")
        val version = runCatching { app.packageManager.getPackageInfo(app.packageName, 0).versionName }.getOrNull()
        @Suppress("DEPRECATION")
        val moduleVersion = runCatching { app.packageManager.getPackageArchiveInfo(moduleInfo.sourceDir,0)?.versionName }.getOrNull()
        writer = HookFileLogger(File(app.cacheDir, "purequark/logs"),
            "=== PureQuark $moduleVersion | host=${app.packageName} $version | Android=${Build.VERSION.SDK_INT} | device=${Build.MANUFACTURER} ${Build.MODEL} | pid=${Process.myPid()} ===")
        val settings = ModuleSettings.fromHost(app)
        settings.migrateDetailedLogging()
        detailed = settings.snapshot().detailedLogging
        unbind = settings.listen { detailed = settings.snapshot().detailedLogging }
        if (detailed) pending.forEach { (level,message) -> writer?.write(level,message) }
        pending.clear()
    }
    @Synchronized fun write(priority: Int, message: String, error: Throwable? = null) {
        val text = if (error == null) message else buildString {
            append(message).append(" type=").append(error.javaClass.name)
            error.stackTrace.forEach { append("\n at ").append(it) }
        }
        if (writer == null) {
            if (pending.size >= 200) pending.removeFirst()
            pending.addLast(priority to text)
            return
        }
        if (!detailed) return
        // Payload-free diagnostic producers keep account data and stream addresses out.
        writer?.write(priority, text)
    }
    fun files(): HookFileLogger = checkNotNull(writer) { "File logger is not initialized" }
    fun path(context: Context): String = writer?.path ?: File(context.cacheDir, "purequark/logs").absolutePath
    fun detail(message: String, sink: (Int, String) -> Unit) {
        if (detailed) sink(Log.DEBUG, message)
    }
}
