package com.purequark.app.compat

import android.content.Context
import android.app.Application
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import com.purequark.app.hook.ModuleMain
import com.purequark.app.debug.StartupPerformance
import com.purequark.app.config.ModuleSettings
import com.purequark.app.hook.FlutterInitializationHook
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import android.util.Log
import androidx.core.content.edit

internal object DexScanRuntime {
    data class Status(val id: String, val feature: String, val target: String,
                      val state: String, val detail: String, val updatedAt: Long)
    private data class Session(val application: Application, val loader: ClassLoader,
                               val module: ModuleMain, val fingerprint: String, val automaticIds: Set<String>)
    @Volatile private var session: Session? = null
    private val statuses = ConcurrentHashMap<String,Status>()
    private val scanning = AtomicBoolean()
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r,"PureQuark-DexScan").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    val running: Boolean get() = scanning.get()

    @Synchronized fun bind(context: Context, loader: ClassLoader, module: ModuleMain) {
        if (session != null) return
        val app = (context.applicationContext ?: context) as? Application
            ?: error("Dex scan runtime requires an Application")
        val dex = DexLocator.get(app,loader,module)
        val settings = ModuleSettings.fromHost(app).snapshot()
        val automaticIds = DexTargetsRegistry.targets.filter { it.enabled(settings) }.mapTo(linkedSetOf()) { it.id }
        session = Session(app,loader,module,dex.fingerprint,automaticIds)
        val prefs = app.getSharedPreferences("purequark_scan_state_v1",Context.MODE_PRIVATE)
        val current = prefs.getString("fingerprint",null) == dex.fingerprint
        for (target in DexTargetsRegistry.targets) {
            val saved = if (current) runCatching { JSONObject(prefs.getString(target.id,null) ?: "") }.getOrNull() else null
            statuses[target.id] = Status(target.id,target.feature,target.target,
                saved?.optString("state")?.takeIf { it in terminalStates }
                    ?: if (target.id in automaticIds) "pending" else "disabled",
                saved?.optString("detail").orEmpty(),saved?.optLong("updatedAt") ?: 0L)
        }
        scheduleAutomatic(app) {
            val force = prefs.getBoolean("full_scan_pending",false)
            if (force || statuses.values.any { it.state == "pending" } || dex.hasPendingProfiles) scan(force)
        }
    }

    /** Let the first Activity settle; the fallback also covers late attachment. */
    private fun scheduleAutomatic(app: Application, action: () -> Unit) {
        lateinit var observer: Application.ActivityLifecycleCallbacks
        val automatic = object : Runnable {
            override fun run() {
                if (FlutterInitializationHook.preparing) {
                    main.postDelayed(this, 1_000)
                    return
                }
                app.unregisterActivityLifecycleCallbacks(observer)
                action()
            }
        }
        observer = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) {
                main.removeCallbacks(automatic)
                main.postDelayed(automatic, 4_500)
            }
            override fun onActivityCreated(activity: Activity, state: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivityStopped(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, state: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        }
        app.registerActivityLifecycleCallbacks(observer)
        main.postDelayed(automatic, 12_000)
    }
    fun statuses(): List<Status> = DexTargetsRegistry.targets.map { target ->
        statuses[target.id] ?: Status(target.id,target.feature,target.target,"pending","",0)
    }
    fun summary(): String = statuses().let { list -> "${list.count { it.state == "success" }} / ${list.size}" }
    fun scan(force: Boolean = true): Boolean {
        val s = session ?: return false
        val prefs = s.application.getSharedPreferences("purequark_scan_state_v1",Context.MODE_PRIVATE)
        if (!scanning.compareAndSet(false,true)) {
            if (force) prefs.edit { putBoolean("full_scan_pending",true) }
            return false
        }
        prefs.edit { putBoolean("full_scan_pending",false) }
        worker.execute {
            try {
                try { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND) }
                catch (_:Exception) { /* Scanning still runs if the OS rejects the priority change. */ }
                val dex = DexLocator.get(s.application,s.loader,s.module)
                if (force) dex.beginFullScan()
                StartupPerformance.measure(s.module,"dex.scan") {
                    // Automatic warm-up keeps installed targets; one session serves all missing targets.
                    dex.batch {
                        for (target in DexTargetsRegistry.targets) {
                            if (!force && target.id !in s.automaticIds) continue
                            if (!force && statuses[target.id]?.state in terminalStates) continue
                            statuses[target.id] = Status(target.id,target.feature,target.target,"scanning","正在校验定位目标",System.currentTimeMillis())
                            statuses[target.id] = try {
                                val detail = StartupPerformance.measure(s.module,"dex.scan.${target.id}") {
                                    dex.describeScan { target.resolve(dex,s.application,s.loader,s.module) }
                                }
                                Status(target.id,target.feature,target.target,"success",detail,System.currentTimeMillis())
                            } catch (error: Throwable) {
                                s.module.record(Log.WARN,ModuleMain.TAG,"DEX_SCAN_TARGET_FAILED id=${target.id} type=${error.javaClass.simpleName}")
                                Status(target.id,target.feature,target.target,
                                    if (error is IllegalStateException || error is ReflectiveOperationException) "not_found" else "error",
                                    "定位未通过：${error.javaClass.simpleName}\n${dex.lastScanDetail}",System.currentTimeMillis())
                            }
                        }
                        StartupPerformance.measure(s.module,"dex.profiles") { dex.learnPendingProfiles() }
                    }
                }
                // UI progress is in memory. Persist the completed snapshot in one edit.
                prefs.edit {
                    for (status in statuses.values) {
                        putString(status.id,JSONObject().put("state",status.state).put("detail",status.detail)
                            .put("updatedAt",status.updatedAt).toString())
                    }
                    putString("fingerprint",s.fingerprint)
                }
            } catch (error: Throwable) {
                statuses.replaceAll { _, value -> if (value.state == "scanning" || value.state == "pending")
                    value.copy(state="error",detail=error.javaClass.simpleName,updatedAt=System.currentTimeMillis()) else value }
                s.module.record(Log.ERROR,ModuleMain.TAG,"DEX_SCAN_FAILED",error)
            } finally {
                scanning.set(false)
            }
        }
        return true
    }

    private val terminalStates = setOf("success","not_found","error")
}
