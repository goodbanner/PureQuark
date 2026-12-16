package com.purequark.app.feature.extension.store

import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.os.Handler
import android.os.Looper
import android.util.Log
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.install.ExtensionInstallPolicy
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.permission.ExtensionPermissionPresentation
import com.purequark.app.feature.extension.runtime.ExtensionRuntime
import com.purequark.app.feature.extension.update.ExtensionUpdateCoordinator
import com.purequark.app.feature.extension.update.ExtensionUpdateScheduler
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.extension.ExtensionInstallDialog
import com.purequark.app.ui.extension.ExtensionRemoveDialog
import com.purequark.app.ui.extension.ExtensionStoreIconLoader
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.concurrent.Executors

/** Trusted marketplace protocol adapter. All bytes and transactions go through the common installer. */
internal class ExtensionStoreService(private val module: ModuleMain, private val repository: ExtensionRepository,
                                     private val activity: (Int?) -> Activity?) : AutoCloseable {
    private data class Approval(val id: String, val tab: Int?, val document: String, val origin: String,
                                val manifest: JSONObject, val provider: ExtensionStoreProviderId, val created: Long,
                                val generation: String?,
                                val valid: java.util.concurrent.atomic.AtomicBoolean = java.util.concurrent.atomic.AtomicBoolean(true))
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { Thread(it, "PureQuark-Store").apply { isDaemon = true } }
    private val approvals = mutableMapOf<String, Approval>()
    private val activeApprovals = mutableSetOf<Approval>()
    private val dialogs = mutableMapOf<Int?, Dialog>()
    private val dialogDocuments = mutableMapOf<Int?, String>()
    private val listeners = linkedSetOf<(JSONObject) -> Unit>()
    private var revision = 0L
    private var records = emptyList<ExtensionRecord>()
    private var initialized = false
    private var closed = false
    val updates = ExtensionUpdateCoordinator(repository) { event, error -> module.record(Log.WARN, ModuleMain.TAG, event, error) }
    private val scheduler = ExtensionUpdateScheduler(repository, updates)
    private val subscription = repository.observe { state ->
        if (!state.loading) {
            val before = records.associateBy { it.id }; records = state.extensions.filter { it.packageGeneration != null }
            revision++
            val after = records.associateBy { it.id }
            if (initialized) {
                records.forEach { record ->
                    val old = before[record.id]
                    val event = when {
                        old == null || old.version != record.version -> "management.onInstalled"
                        old.enabled != record.enabled -> if (record.enabled) "management.onEnabled" else "management.onDisabled"
                        else -> null
                    }
                    if (event != null) emit(event, info(record))
                }
                before.keys.filterNot(after::containsKey).forEach { emit("management.onUninstalled", it) }
                listeners.toList().forEach { it(JSONObject().put("snapshot", snapshot())) }
            }
            initialized = true
        }
    }

    fun snapshot(): JSONObject = JSONObject().put("revision", revision).put("installed", JSONArray(records.map(::info)))
    fun observe(listener: (JSONObject) -> Unit): AutoCloseable {
        listeners += listener
        return AutoCloseable { listeners -= listener }
    }
    private fun emit(event: String, value: Any) {
        val data = JSONObject().put("event", event).put("args", JSONArray().put(value)).put("snapshot", snapshot())
        listeners.toList().forEach { it(data) }
    }
    private fun info(record: ExtensionRecord): JSONObject = JSONObject().apply {
        put("id", record.id); put("name", record.name); put("shortName", record.name); put("description", record.description)
        put("version", record.version); put("enabled", record.enabled && ExtensionRuntime.canEnable(repository.state, record))
        put("type", "extension"); put("mayDisable", true); put("installType", if (record.install?.provider != null) "normal" else "development")
        put("permissions", JSONArray(record.permissions)); put("hostPermissions", JSONArray(record.hosts))
        put("disabledReason", if (record.install?.pendingApproval == true) "permissions_increase" else "unknown")
        put("homepageUrl", record.metadata?.homepage ?: ""); put("optionsUrl", ""); put("updateUrl", record.install?.provider?.let {
            ExtensionStoreProviderId.fromWire(it)?.let(ExtensionStoreUrls::endpoint) } ?: "")
    }

    fun dispatch(id: Int, op: String, args: JSONArray, origin: String, tab: Int?, document: String, complete: (JSONObject) -> Unit) {
        fun finish(value: Any? = JSONObject.NULL) { complete(JSONObject().put("id", id).put("ok", true).put("value", value).put("snapshot", snapshot())) }
        fun fail(error: Throwable, code: String = "unknown_error") {
            module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_STORE_API_FAILED op=${op.take(80)} type=${error.javaClass.simpleName}")
            complete(JSONObject().put("id", id).put("ok", false).put("error", error.message?.take(180) ?: "商店操作失败").put("code", code))
        }
        try {
            check(!closed && initialized) { "扩展目录尚未就绪" }
            val uri = URI(origin)
            val provider = when (uri.scheme) {
                "https" -> when (uri.host) {
                    "chromewebstore.google.com" -> ExtensionStoreProviderId.CHROME
                    "microsoftedge.microsoft.com" -> ExtensionStoreProviderId.EDGE
                    else -> error("不受信任的扩展商店")
                }
                else -> error("不受信任的扩展商店")
            }
            check(uri.port in listOf(-1, 443) && uri.rawUserInfo == null && document.matches(Regex("[a-f0-9]{32}"))) { "商店文档无效" }
            fun record(): ExtensionRecord = records.firstOrNull { it.id == args.getString(0) } ?: error("扩展未安装")
            fun result(value: Result<Unit>) = value.fold({ finish() }, { fail(it) })
            when (op) {
                "management.getAll" -> finish(JSONArray(records.map(::info)))
                "management.get" -> finish(info(record()))
                "management.getPermissionWarningsById" -> finish(JSONArray(ExtensionPermissionPresentation.messages(record()).map { it.message }))
                "webstorePrivate.getExtensionStatus" -> {
                    val record = records.firstOrNull { it.id == args.getString(0) }
                    val manifest = args.optString(1).takeIf { it.isNotBlank() }?.let { JSONObject(it) }
                    finish(if (record != null) {
                        if(record.enabled && ExtensionRuntime.canEnable(repository.state, record)) "enabled" else "disabled"
                    } else if(manifest != null && manifest.optInt("manifest_version") < 3) "deprecated_manifest_version" else "installable")
                }
                "webstorePrivate.getFullChromeVersion" -> finish(JSONObject().put("version_number", ExtensionInstallPolicy.ENGINE_VERSION))
                "webstorePrivate.isInIncognitoMode" -> finish(false)
                "webstorePrivate.getMV2DeprecationStatus" -> finish("hard_disable")
                "webstorePrivate.getWebGLStatus" -> finish("webgl_blocked")
                "management.setEnabled" -> {
                    val record = record(); val value = args.getBoolean(1)
                    if (record.enabled == value && record.install?.pendingApproval != true) { finish(); return }
                    val owner = activity(tab) ?: error("网页已关闭")
                    if (value) {
                        check(ExtensionRuntime.canEnable(repository.state, record)) { "此扩展当前无法启用" }
                        dialogs[tab]?.dismiss()
                        dialogs[tab] = ExtensionInstallDialog.show(owner, record, update = record.install?.pendingApproval == true) { approved ->
                            dialogs.remove(tab); dialogDocuments.remove(tab)
                            if (approved) repository.enable(record.id, true, approved = true, expectedGeneration = record.packageGeneration, complete = ::result)
                            else fail(IllegalStateException("用户取消操作"), "user_cancelled")
                        }
                        dialogDocuments[tab] = document
                    } else confirm(owner, tab, document, "停用“${record.name}”？") { approved ->
                        if (approved) repository.enable(record.id, false, complete = ::result) else fail(IllegalStateException("用户取消操作"), "user_cancelled")
                    }
                }
                "management.uninstall" -> {
                    val record = record()
                    val owner = activity(tab) ?: error("网页已关闭")
                    dialogs[tab]?.dismiss()
                    dialogs[tab] = ExtensionRemoveDialog.show(owner, record) { approved, report ->
                        dialogs.remove(tab); dialogDocuments.remove(tab)
                        if (approved) repository.remove(record.id) { removed ->
                            result(removed)
                            if (removed.isSuccess && report && !owner.isFinishing && !owner.isDestroyed) ExtensionRemoveDialog.report(owner, record)
                        } else fail(IllegalStateException("用户取消操作"), "user_cancelled")
                    }
                    dialogDocuments[tab] = document
                }
                "webstorePrivate.beginInstallWithManifest3" -> {
                    val details = args.getJSONObject(0); val extensionId = details.getString("id")
                    check(ExtensionStoreUrls.validId(extensionId)) { "扩展 ID 无效" }
                    val manifest = JSONObject(details.getString("manifest")); ExtensionInstallPolicy.validateRuntime(manifest)
                    val preview = ExtensionRecord(extensionId, details.optString("localizedName").ifBlank { manifest.getString("name") }.take(300),
                        manifest.getString("version"), manifest.optString("description"), 0,
                        strings(manifest.optJSONArray("permissions")).filterNot { it.contains("://") || it == "<all_urls>" },
                        declaredHosts(manifest), null, null)
                    activeApprovals.filter { android.os.SystemClock.elapsedRealtime() - it.created > 5 * 60_000 }.toList().forEach {
                        it.valid.set(false); activeApprovals -= it
                    }
                    val approval = Approval(extensionId, tab, document, origin, manifest, provider, android.os.SystemClock.elapsedRealtime(),
                        repository.state.extensions.firstOrNull { it.id == extensionId }?.packageGeneration)
                    check(activeApprovals.size < 32) { "等待处理的安装过多" }
                    activeApprovals += approval
                    approvals.remove(key(tab, document, extensionId))?.valid?.set(false)
                    val owner = activity(tab) ?: error("网页已关闭")
                    dialogs[tab]?.dismiss()
                    dialogs[tab] = ExtensionInstallDialog.show(owner, preview, icon = { view ->
                        ExtensionStoreIconLoader.bind(view, details.optString("iconUrl"), provider)
                    }) { allowed ->
                        dialogs.remove(tab); dialogDocuments.remove(tab)
                        if (allowed && !closed && approval.valid.get()) { approvals[key(tab, document, extensionId)] = approval; finish("") }
                        else { activeApprovals -= approval; fail(IllegalStateException("用户取消安装"), "user_cancelled") }
                    }
                    dialogDocuments[tab] = document
                }
                "webstorePrivate.completeInstall" -> {
                    val extensionId = args.getString(0)
                    val approval = checkNotNull(approvals.remove(key(tab, document, extensionId))) { "本页面没有有效安装批准" }
                    check(approval.valid.get() && approval.origin == origin && approval.provider == provider &&
                        android.os.SystemClock.elapsedRealtime() - approval.created <= 5 * 60_000) { "安装批准已过期" }
                    worker.execute {
                        val update = runCatching { checkNotNull(ExtensionStoreProviders.get(provider).queryUpdate(extensionId)) { "商店未返回可安装版本" } }
                        main.post {
                            update.fold({ manifest ->
                                if (!approval.valid.get() || closed) { fail(IllegalStateException("商店文档已关闭")); return@fold }
                                val detail = if (provider == ExtensionStoreProviderId.CHROME) "https://chromewebstore.google.com/detail/$extensionId"
                                    else "https://microsoftedge.microsoft.com/addons/detail/$extensionId"
                                val valid = { approval.valid.get() && repository.state.extensions.firstOrNull { it.id == extensionId }?.packageGeneration == approval.generation }
                                repository.installs.installStore(manifest, detail, approval.manifest, true, valid) { installed ->
                                    activeApprovals -= approval
                                    installed.fold({ record ->
                                        module.record(Log.INFO,ModuleMain.TAG,"EXTENSION_STORE_COMMITTED provider=${provider.wireName} id=${record.id} version=${record.version} enabled=${record.enabled}")
                                        finish()
                                    }, { fail(it) })
                                }
                            }, { activeApprovals -= approval; fail(it) })
                        }
                    }
                }
                else -> fail(UnsupportedOperationException("未支持此商店接口"), "unsupported")
            }
        } catch (error: Exception) { fail(error) }
    }

    private fun confirm(owner: Activity, tab: Int?, document: String, title: String, complete: (Boolean) -> Unit) {
        dialogs[tab]?.dismiss()
        var answered = false
        fun answer(value: Boolean) { if (!answered) { answered = true; dialogs.remove(tab); dialogDocuments.remove(tab); complete(value) } }
        dialogs[tab] = AlertDialog.Builder(owner).setTitle(title).setNegativeButton("取消") { _, _ -> answer(false) }
            .setPositiveButton("确认") { _, _ -> answer(true) }.setOnCancelListener { answer(false) }.create().also { dialog ->
                dialog.setOnDismissListener { answer(false) }; dialog.show()
            }
        dialogDocuments[tab] = document
    }
    fun cancelDocument(tab: Int?, document: String? = null) {
        fun matches(approval: Approval) = approval.tab == tab && (document == null || approval.document == document)
        activeApprovals.filter(::matches).forEach { it.valid.set(false) }
        activeApprovals.removeAll(::matches)
        approvals.entries.removeAll { matches(it.value) }
        if(document == null || dialogDocuments[tab] == document) {
            dialogDocuments.remove(tab); dialogs.remove(tab)?.cancel()
        }
    }
    private fun key(tab: Int?, document: String, id: String) = "$tab:$document:$id"
    override fun close() {
        closed = true; activeApprovals.forEach { it.valid.set(false) }; approvals.clear(); activeApprovals.clear()
        dialogs.values.toList().forEach { it.cancel() }; dialogs.clear(); dialogDocuments.clear(); listeners.clear()
        subscription.close(); scheduler.close(); worker.shutdownNow()
    }
    private fun strings(array: JSONArray?): List<String> = if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }
    private fun declaredHosts(manifest: JSONObject): List<String> {
        val scripts = manifest.optJSONArray("content_scripts")
        return (strings(manifest.optJSONArray("host_permissions")) + strings(manifest.optJSONArray("permissions")).filter { it.contains("://") || it == "<all_urls>" } +
            (0 until (scripts?.length() ?: 0)).flatMap { strings(scripts?.getJSONObject(it)?.optJSONArray("matches")) }).distinct()
    }
}
