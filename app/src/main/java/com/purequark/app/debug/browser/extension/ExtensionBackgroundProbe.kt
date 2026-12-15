package com.purequark.app.debug.browser.extension

import android.app.Activity
import android.app.AlertDialog
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.LinearLayout
import android.widget.TextView
import com.purequark.app.debug.ModuleLog
import com.purequark.app.debug.browser.BrowserProbeTargets
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import com.purequark.app.feature.extension.resource.ExtensionResourceServer
import com.purequark.app.feature.extension.runtime.storage.ExtensionLocalStorage
import com.purequark.app.feature.extension.runtime.session.ExtensionSessionLease
import com.purequark.app.hook.ModuleMain
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.UUID
import java.util.concurrent.Executors

/** Manual single-extension test; never starts automatically or adds scripts to ordinary tabs. */
internal object ExtensionBackgroundProbe {
    private var active = WeakReference<AlertDialog>(null)
    @android.annotation.SuppressLint("SetTextI18n") // Diagnostic-only Chinese report; not an extension UI string.
    fun show(activity: Activity, module: ModuleMain, record: ExtensionRecord, packages: ExtensionPackageStore) {
        if (active.get()?.isShowing == true) return
        val generation = record.packageGeneration ?: run {
            android.widget.Toast.makeText(activity, "请重新导入原扩展包以保存完整文件", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val lease = Any()
        if (!ExtensionSessionLease.acquire(record.id, lease)) {
            android.widget.Toast.makeText(activity, "该扩展已有验证会话，请先关闭原控制台标签页", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        val main = Handler(Looper.getMainLooper())
        val io = Executors.newSingleThreadExecutor { task -> Thread(task, "PureQuark-ExtensionSetup").apply { isDaemon = true } }
        val text = TextView(activity).apply { text = "正在验证原版后台、页面、端口通信和本地存储。"; setPadding(24,24,24,24) }
        val body = LinearLayout(activity).apply { orientation = LinearLayout.VERTICAL; addView(text) }
        var closed = false
        var target: BrowserProbeTargets? = null
        var server: ExtensionResourceServer? = null
        val probeKey = "__purequark_runtime_probe_${UUID.randomUUID()}"
        val expected = UUID.randomUUID().toString()
        val storageDirectory = File(activity.filesDir, "purequark_extensions/storage")
        val dialog = AlertDialog.Builder(activity).setTitle("扩展后台启动验证").setView(body).setNegativeButton("关闭", null).create()
        fun log(event: String) { val line = "EXTENSION_BOOTSTRAP_$event revision=4"; Log.i("PureQuark",line); ModuleLog.write(Log.INFO,line) }
        fun close() {
            if (closed) return
            closed = true; main.removeCallbacksAndMessages(null)
            ExtensionSessionLease.closing(record.id, lease)
            target?.let { body.removeView(it.view); it.close() }; target = null
            val closing = server
            closing?.close(); server = null
            // Session-owned random key only. Keep cleanup off the UI thread, including cancellation.
            io.execute {
                try {
                    if (closing?.awaitStopped() == false) log("STORAGE_CLEANUP_WAIT timedOut=true")
                    ExtensionLocalStorage(storageDirectory, record.id).dispatch("remove", probeKey)
                    log("STORAGE_CLEANUP ok=true")
                } catch (error: Exception) { log("STORAGE_CLEANUP ok=false type=${error.javaClass.simpleName}") }
                finally { ExtensionSessionLease.release(record.id, lease) }
            }
            io.shutdown()
            log("CLOSED")
        }
        dialog.setOnDismissListener { close(); if (active.get() === dialog) active.clear() }
        active = WeakReference(dialog); dialog.show()
        io.execute {
            val prepared = runCatching {
                val manifest = packages.manifest(record.id, generation)
                check(manifest.optInt("manifest_version") == 3) { "本轮只验证 MV3 后台 worker" }
                val background = checkNotNull(manifest.optJSONObject("background")) { "扩展未声明后台" }.getString("service_worker")
                check(manifest.optJSONObject("background")?.optString("type") != "module") { "本轮尚未支持 module 后台" }
                check(packages.resource(record.id, generation, background) != null) { "后台文件缺失，请重新导入" }
                val info = android.content.pm.ApplicationInfo(module.moduleApplicationInfo).apply {
                    publicSourceDir = sourceDir; splitPublicSourceDirs = splitSourceDirs
                }
                val assets = activity.packageManager.getResourcesForApplication(info).assets
                val sources = listOf("extension-runtime.js", "extension-probe.js", "extension-ports.js",
                    "extension-message-router.js", "extension-page-transport.js").associateWith { name ->
                    assets.open("extension_runtime/$name").bufferedReader().use { it.readText() }
                }
                val probe = JSONObject().put("key", probeKey).put("expected", expected)
                val language = Locale.getDefault().toLanguageTag()
                val candidates = listOf(language.replace('-', '_'), language.substringBefore('-'), manifest.optString("default_locale"))
                val messages = candidates.firstNotNullOfOrNull { languageName ->
                    packages.resource(record.id, generation, "_locales/$languageName/messages.json")?.let { JSONObject(it.readText()) }
                } ?: JSONObject()
                val storage = ExtensionLocalStorage(storageDirectory, record.id)
                val config = JSONObject().put("id", record.id).put("manifest", manifest).put("messages", messages)
                    .put("language", language).put("background", background)
                val documents = ExtensionProbeAssets(packages, record, generation, config, sources, probe)
                ExtensionResourceServer({ packages.resource(record.id, generation, it) },
                    documents::generated, storage) { facts -> log("STORAGE_$facts") }
            }
            main.post {
                if (closed) { prepared.getOrNull()?.close(); return@post }
                prepared.fold({ local ->
                    server = local
                    try {
                        val uc = BrowserProbeTargets(activity).also { target = it }
                        body.addView(uc.view, LinearLayout.LayoutParams(-1, (360 * activity.resources.displayMetrics.density).toInt()))
                        log("BEGIN original=true network=loopback_only userScripts=false worker=dedicated_not_service_worker http=phased_reads expectContinue=true idleResponse=false")
                        uc.load(local.base + "_pq/probe.html")
                        var polls = 0
                        fun poll() {
                            if (closed) return
                            uc.evaluate("ordinary", "window.pqRuntimeProbe||null") { raw -> main.post result@{
                                if (closed) return@result
                                val value = runCatching { raw?.let { JSONTokener(it).nextValue() } as? String }.getOrNull()
                                val facts = value?.let { runCatching { JSONObject(it) }.getOrNull() }
                                if (facts?.optBoolean("done") == true || ++polls >= 57) {
                                    val loaded = facts?.optBoolean("workerLoaded") == true
                                    val ping = facts?.optBoolean("ping") == true
                                    val stored = facts?.optBoolean("storageRoundTrip") == true
                                    val restarted = facts?.optBoolean("workerRestart") == true
                                    val persisted = facts?.optBoolean("storagePersisted") == true
                                    val ports = facts?.optBoolean("ports") == true
                                    val disconnected = facts?.optBoolean("portDisconnect") == true
                                    val isolated = facts?.optBoolean("portIsolation") == true
                                    val originalPage = facts?.optBoolean("originalPage") == true
                                    val originalPort = facts?.optBoolean("originalPort") == true
                                    val pagePortReply = facts?.optBoolean("originalPortResponse") == true
                                    val pageMessageReply = facts?.optBoolean("originalMessageResponse") == true
                                    val steps = facts?.optJSONArray("steps")
                                    for (index in 0 until (steps?.length() ?: 0)) {
                                        val step = steps?.optJSONObject(index) ?: continue
                                        fun label(name: String): String = step.optString(name).takeIf {
                                            it.matches(Regex("[A-Za-z_]{1,48}"))
                                        } ?: "unknown"
                                        log("STORAGE_STEP stage=${label("stage")} ok=${step.optBoolean("ok")} code=${label("code")} http=${step.optInt("http")} request=${step.optLong("requestId",-1)} type=${label("type")} hasKey=${step.optBoolean("hasKey")} actualType=${label("actualType")}")
                                    }
                                    val missing = facts?.optJSONArray("unsupported")
                                    val apis = (0 until (missing?.length() ?: 0)).mapNotNull { index -> missing?.optString(index)
                                        ?.takeIf { it.matches(Regex("[A-Za-z.]{1,80}")) } }.joinToString(",")
                                    val errors = facts?.optJSONArray("errorApis")
                                    val rejected = (0 until (errors?.length() ?: 0)).mapNotNull { index -> errors?.optString(index)
                                        ?.takeIf { it.matches(Regex("[A-Za-z.]{1,80}")) } }.joinToString(",")
                                    log("RESULT loaded=$loaded ping=$ping storage=$stored restarted=$restarted persisted=$persisted ports=$ports disconnect=$disconnected isolated=$isolated originalPage=$originalPage originalPort=$originalPort pagePortReply=$pagePortReply pageMessageReply=$pageMessageReply originalElements=${facts?.optInt("originalElements") ?: 0} unsupported=$apis errors=${facts?.optJSONArray("errors")?.length() ?: -1}")
                                    if (rejected.isNotEmpty()) log("REJECTED apis=$rejected")
                                    text.text = "后台加载：$loaded\n消息往返：$ping\n存储读写：$stored\n重开保持：$persisted\n原版端口通信：$ports\n断开／隔离：$disconnected／$isolated\n原版页面加载：$originalPage\n原版页面发起端口：$originalPort\n请导出完整日志。尚不代表扩展可以执行用户脚本。"
                                    close()
                                } else main.postDelayed({ poll() }, 1000)
                            } }
                        }
                        main.postDelayed({ poll() }, 1000)
                        main.postDelayed({ if (!closed) { log("TIMEOUT"); text.text = "验证超时，请导出日志"; close() } }, 60000)
                    } catch (error: Exception) { module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_BOOTSTRAP_FAILED", error); text.text = "后台验证失败，请导出日志"; close() }
                }, { error -> module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_BOOTSTRAP_SETUP_FAILED", error); text.text = error.message ?: "准备失败"; close() })
            }
        }
    }
}
