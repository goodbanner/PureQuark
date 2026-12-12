package com.purequark.app.compat

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.core.content.edit
import com.purequark.app.debug.StartupPerformance
import com.purequark.app.hook.FlutterInitializationHook
import com.purequark.app.hook.ModuleMain
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

internal object DexScanRuntime {
    data class Status(val id: String, val feature: String, val target: String,
                      val state: String, val detail: String, val updatedAt: Long)
    private class Session(app: Application, val loader: ClassLoader, val module: ModuleMain,
                          val dex: DexLocator, val complete: () -> Unit) {
        val prefs: SharedPreferences = app.getSharedPreferences("purequark_scan_state_v1", Context.MODE_PRIVATE)
    }
    @Volatile private var session: Session? = null
    private val statuses = ConcurrentHashMap<String, Status>()
    private val queue = DexScanQueue()
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "PureQuark-DexScan").apply { isDaemon = true }
    }
    private val main = Handler(Looper.getMainLooper())
    private var foreground = WeakReference<Activity>(null)
    fun foregroundActivity(): Activity? = foreground.get()?.takeUnless { it.isFinishing || it.isDestroyed }
    val running: Boolean get() = queue.running

    @Synchronized fun bind(context: Context, loader: ClassLoader, module: ModuleMain, complete: () -> Unit) {
        if (session != null) return
        val app = (context.applicationContext ?: context) as? Application
            ?: error("Dex scan runtime requires an Application")
        val s = Session(app, loader, module, DexLocator.get(app, loader, module), complete)
        session = s
        val current = s.prefs.getString("fingerprint", null) == s.dex.fingerprint
        for (target in DexTargetsRegistry.targets) {
            val saved = if (current) runCatching { JSONObject(s.prefs.getString(target.id, null) ?: "") }.getOrNull() else null
            statuses[target.id] = Status(target.id, target.feature, target.target,
                DexScanFailure.restoredState(saved?.optString("state")),
                saved?.optString("detail").orEmpty(), saved?.optLong("updatedAt") ?: 0)
        }
        scheduleAutomatic(app) {
            val force = s.prefs.getBoolean("full_scan_pending", false)
            if (force || statuses.values.any { it.state == "pending" }) scan(force)
        }
    }

    private fun scheduleAutomatic(app: Application, action: () -> Unit) {
        val dispatched = AtomicBoolean()
        lateinit var observer: Application.ActivityLifecycleCallbacks
        val automatic = object : Runnable {
            override fun run() {
                if (dispatched.get()) return
                if (FlutterInitializationHook.preparing) { main.postDelayed(this, 1_000); return }
                if (!dispatched.compareAndSet(false, true)) return
                main.removeCallbacks(this)
                action()
            }
        }
        observer = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                foreground = WeakReference(activity)
                if (!dispatched.get()) main.postDelayed(automatic, 4_500)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) { if (foreground.get() === activity) foreground.clear() }
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) { if (foreground.get() === activity) foreground.clear() }
        }
        app.registerActivityLifecycleCallbacks(observer)
        main.postDelayed(automatic, 12_000)
    }

    fun statuses(): List<Status> = DexTargetsRegistry.targets.map { target ->
        statuses[target.id] ?: Status(target.id, target.feature, target.target, "pending", "", 0)
    }
    fun summary(): String = statuses().let { list -> "${list.count { it.state == "success" }} / ${list.size}" }

    /** A previously successful status cannot hide a missing/invalid method cache. */
    fun awaitTarget(id: String) {
        statuses.computeIfPresent(id) { _, status ->
            if (status.state == "success") status.copy(state = "pending", detail = "缓存校验未通过，等待后台解析") else status
        }
    }

    fun scan(force: Boolean = true): Boolean {
        val s = session ?: return false
        if (!queue.request(force)) {
            if (force) s.prefs.edit { putBoolean("full_scan_pending", true) }
            return false
        }
        worker.execute {
            try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
            catch (_: Exception) { /* Priority failure must not prevent scanning. */ }
            var full = force
            do {
                try {
                    s.prefs.edit { putBoolean("full_scan_pending", false) }
                    runScan(s, full)
                } catch (error: Throwable) {
                    s.module.record(Log.WARN, ModuleMain.TAG, "DEX_SCAN_SESSION_FAILED type=${error.javaClass.simpleName}")
                } finally {
                    full = queue.complete()
                }
                if (!full) main.post {
                    runCatching { s.complete() }.onFailure { error ->
                        s.module.record(Log.WARN, ModuleMain.TAG, "DEX_INSTALL_COMPLETION_FAILED type=${error.javaClass.simpleName}")
                    }
                }
            } while (full)
        }
        return true
    }

    private fun runScan(s: Session, force: Boolean) {
        val dex = s.dex
        val reportedFailures = mutableSetOf<String>()
        fun reportFailure(error: Throwable): String {
            val detail = DexScanFailure.detail(error)
            if (reportedFailures.add(detail)) s.module.record(Log.WARN, ModuleMain.TAG,
                "DEX_SCAN_FAILURE $detail", DexScanFailure.sanitized(error))
            return detail
        }
        try {
            dex.scan {
                if (force) dex.beginFullScan()
                StartupPerformance.measure(s.module, "dex.scan") {
                    dex.batch {
                        for (target in DexTargetsRegistry.targets) {
                            if (!force && statuses[target.id]?.state in terminalStates) continue
                            statuses[target.id] = Status(target.id, target.feature, target.target, "scanning", "正在校验定位目标", System.currentTimeMillis())
                            statuses[target.id] = try {
                                val detail = StartupPerformance.measure(s.module, "dex.scan.${target.id}") {
                                    dex.describeScan {
                                        target.resolve(dex, s.loader, s.module)
                                        if (target.id == "video.subtitle") dex.prepareSubtitleNative()
                                    }
                                }
                                Status(target.id, target.feature, target.target, "success", detail, System.currentTimeMillis())
                            } catch (error: Throwable) {
                                s.module.record(Log.WARN, ModuleMain.TAG, "DEX_SCAN_TARGET_FAILED id=${target.id} type=${error.javaClass.simpleName}")
                                val environment = DexScanFailure.environment(error)
                                Status(target.id, target.feature, target.target,
                                    if (environment) "environment_error" else if (error is IllegalStateException || error is ReflectiveOperationException) "not_found" else "error",
                                    (if (environment) "解析环境初始化失败，下次启动重试：" else "定位未通过：") +
                                        reportFailure(error) + "\n${dex.lastScanDetail}", System.currentTimeMillis())
                            }
                            Thread.yield()
                        }
                        StartupPerformance.measure(s.module, "dex.profiles") { dex.learnPendingProfiles() }
                    }
                }
            }
        } catch (error: Throwable) {
            statuses.replaceAll { _, value -> if (value.state in setOf("pending", "scanning"))
                value.copy(state = if (DexScanFailure.environment(error)) "environment_error" else "error",
                    detail = reportFailure(error), updatedAt = System.currentTimeMillis()) else value }
            s.module.record(Log.WARN, ModuleMain.TAG, "DEX_SCAN_FAILED type=${error.javaClass.simpleName}")
        } finally {
            try {
                s.prefs.edit {
                    for (status in statuses.values) putString(status.id, JSONObject().put("state", status.state)
                        .put("detail", status.detail).put("updatedAt", status.updatedAt).toString())
                    putString("fingerprint", dex.fingerprint)
                }
            } catch (error: Exception) {
                s.module.record(Log.WARN, ModuleMain.TAG, "DEX_SCAN_STATE_SAVE_FAILED type=${error.javaClass.simpleName}")
            }
        }
    }

    private val terminalStates = setOf("success", "not_found", "error", "environment_error")
}
