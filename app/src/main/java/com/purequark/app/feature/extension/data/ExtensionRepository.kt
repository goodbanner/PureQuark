package com.purequark.app.feature.extension.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.purequark.app.feature.extension.metadata.ExtensionLocaleResolver
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.model.HostAccess
import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors
import com.purequark.app.feature.extension.install.ExtensionInstallCoordinator
import com.purequark.app.feature.extension.store.ExtensionStoreService

internal class ExtensionRepository(context: Context, private val report: (String, Throwable) -> Unit) {
    private val app = context.applicationContext ?: context
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "PureQuark-Extensions").apply { isDaemon = true }
    }
    private val observers = linkedSetOf<(ExtensionUiState) -> Unit>()
    @Volatile var state = ExtensionUiState()
        private set
    private var stored = ExtensionUiState(loading = false)
    private var loadFailed = false
    private var localeKey = ""
    private val directory = File(app.filesDir, "purequark_extensions")
    private val catalog = AtomicFile(File(directory, "catalog.json"))
    val packages = ExtensionPackageStore(File(directory, "packages"))
    val installs by lazy { ExtensionInstallCoordinator(app, this, report) }
    var storeService: ExtensionStoreService? = null

    init {
        worker.execute {
            try {
                if (catalog.baseFile.exists()) stored = ExtensionCatalogCodec.decode(JSONObject(catalog.openRead().bufferedReader().use { it.readText() }))
                runCatching { packages.prune(stored.extensions) }.onFailure { report("EXTENSION_OLD_PACKAGES_CLEANUP_FAILED",it) }
                publish(stored)
            } catch (error: Exception) {
                loadFailed = true
                report("EXTENSION_CATALOG_READ_FAILED", error)
                publish(stored.copy(error = "扩展信息读取失败，原文件已保留"))
            }
        }
    }

    fun observe(observer: (ExtensionUiState) -> Unit): AutoCloseable {
        check(Looper.myLooper() == Looper.getMainLooper())
        observers += observer
        observer(state)
        refreshLocale()
        return AutoCloseable { main.post { observers -= observer } }
    }

    fun refreshLocale() {
        val current = locales()
        val key = current.joinToString { it.toLanguageTag() }
        if (key == localeKey) return
        localeKey = key
        worker.execute { if (!loadFailed) publish(stored) }
    }

    fun enable(id: String, value: Boolean, approved: Boolean = false, expectedGeneration: String? = null, complete: (Result<Unit>) -> Unit = {}) {
        mutate(complete) {
            val record = extensions.firstOrNull { it.id == id } ?: error("扩展未安装")
            check(!approved || record.packageGeneration == expectedGeneration) { "扩展版本已变更，请重新确认权限" }
            check(!value || record.install?.pendingApproval != true || approved) { "请先确认更新后的扩展权限" }
            copy(extensions = extensions.map { if (it.id != id) it else it.copy(enabled = value,
                install = it.install?.let { metadata -> if (approved) metadata.copy(pendingApproval = false) else metadata }) })
        }
    }
    fun allowUserScripts(id: String, value: Boolean) = edit(id) { copy(userScriptsAllowed = value) }
    fun pinMenu(value: Boolean) = update { copy(menuPinned = value) }
    fun developer(value: Boolean) = update { copy(developerMode = value) }
    fun allowSite(origin: String, allow: Boolean) = update {
        copy(blockedSites = if (allow) blockedSites - origin else blockedSites + origin)
    }
    fun pinAction(id: String, value: Boolean) = edit(id) { copy(pinned = value) }
    fun access(id: String, value: HostAccess, origin: String?) = edit(id) {
        copy(access = value, sites = if (value == HostAccess.ON_SITE && origin != null) sites + origin else sites)
    }
    fun remove(id: String, complete: (Result<Unit>) -> Unit = {}) = mutate(complete) {
        check(extensions.any { it.id == id }) { "扩展未安装" }
        copy(extensions = extensions.filterNot { it.id == id })
    }

    /** Reimport atomically commits a complete package while preserving pin and website settings. */
    fun importPackage(uri: android.net.Uri, complete: (String) -> Unit) {
        installs.importLocal(uri) { result -> complete(result.fold(
            { "已保存完整扩展包，可在管理页设置启用状态" },
            { it.message?.take(140) ?: "扩展读取失败" })) }
    }

    /** Called only with an extracted immutable generation. The catalogue is the single commit point. */
    fun commitPrepared(record: ExtensionRecord, expectedGeneration: String?, valid: () -> Boolean = { true }, complete: (Result<ExtensionRecord>) -> Unit) {
        worker.execute {
            val result = runCatching {
                check(!loadFailed) { "请先处理扩展信息读取错误" }
                check(valid()) { "安装操作已取消或页面已关闭" }
                val previous = stored.extensions.firstOrNull { it.id == record.id }
                check(previous?.packageGeneration == expectedGeneration) { "扩展已被修改，请重试" }
                val updated = com.purequark.app.feature.extension.install.ExtensionInstallPolicy.replacement(previous,record)
                save(stored.copy(extensions = stored.extensions.filterNot { it.id == record.id } + updated))
                updated
            }
            result.onFailure { error ->
                record.packageGeneration?.let { generation -> packages.discard(record.id, generation) }
                report("EXTENSION_INSTALL_COMMIT_FAILED", error)
            }
            // publish runs first, allowing process owners to stop the old generation before callers see success.
            main.post { complete(result) }
        }
    }

    fun updateCheck(id: String, generation: String?, checked: Long, next: Long, failures: Int, error: String?) = update {
        copy(extensions = extensions.map { record -> if (record.id != id || record.packageGeneration != generation) record else
            record.copy(install = record.install?.copy(lastCheck = checked, nextCheck = next, failures = failures, updateError = error)) })
    }

    fun acknowledgeEvent(id: String, generation: String?) = edit(id) {
        if (packageGeneration != generation) this else copy(install = install?.copy(event = null, previousVersion = null))
    }

    private fun mutate(complete: (Result<Unit>) -> Unit, change: ExtensionUiState.() -> ExtensionUiState) {
        worker.execute {
            val result = runCatching { check(!loadFailed); save(stored.change()) }
            result.onFailure { report("EXTENSION_CATALOG_WRITE_FAILED", it) }
            main.post { complete(result) }
        }
    }

    private fun locales(): List<Locale> {
        val list = app.resources.configuration.locales
        return (0 until list.size()).map(list::get).ifEmpty { listOf(Locale.getDefault()) }
    }
    private fun edit(id: String, transform: ExtensionRecord.() -> ExtensionRecord) = update {
        copy(extensions = extensions.map { if (it.id == id) transform(it) else it })
    }
    private fun update(change: ExtensionUiState.() -> ExtensionUiState) {
        worker.execute {
            try {
                check(!loadFailed)
                save(stored.change())
            } catch (error: Exception) {
                report("EXTENSION_CATALOG_WRITE_FAILED", error)
                publish(stored.copy(error = "设置保存失败，原状态未修改"))
            }
        }
    }
    private fun save(value: ExtensionUiState) {
        check(directory.isDirectory || directory.mkdirs())
        val output = catalog.startWrite()
        try {
            output.write(ExtensionCatalogCodec.encode(value).toString().toByteArray(Charsets.UTF_8))
            catalog.finishWrite(output)
        } catch (error: Throwable) {
            catalog.failWrite(output)
            throw error
        }
        stored = value.copy(loading = false, error = null)
        publish(stored)
    }
    private fun publish(value: ExtensionUiState) {
        val current = locales()
        val localized = value.copy(extensions = value.extensions.map { ExtensionLocaleResolver.resolve(it, current) })
        main.post { state = localized; observers.toList().forEach { it(localized) } }
    }
}
