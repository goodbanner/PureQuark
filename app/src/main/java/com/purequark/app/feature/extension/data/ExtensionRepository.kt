package com.purequark.app.feature.extension.data

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.AtomicFile
import com.purequark.app.feature.extension.importer.ExtensionPackageReader
import com.purequark.app.feature.extension.metadata.ExtensionLocaleResolver
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.model.HostAccess
import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import org.json.JSONObject
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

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

    init {
        worker.execute {
            try {
                if (catalog.baseFile.exists()) stored = ExtensionCatalogCodec.decode(JSONObject(catalog.openRead().bufferedReader().use { it.readText() }))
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

    fun enable(id: String, value: Boolean) = edit(id) { copy(enabled = value) }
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
    fun remove(id: String) {
        worker.execute {
            try {
                check(!loadFailed)
                val record = stored.extensions.firstOrNull { it.id == id } ?: return@execute
                save(stored.copy(extensions = stored.extensions.filterNot { it.id == id }))
                record.packageGeneration?.let { packages.discard(id, it) }
            } catch (error: Exception) { report("EXTENSION_REMOVE_FAILED", error) }
        }
    }

    /** Reimport atomically commits a complete package while preserving pin and website settings. */
    fun importPackage(uri: android.net.Uri, complete: (String) -> Unit) {
        worker.execute {
            val message = try {
                check(!loadFailed) { "请先处理扩展信息读取错误" }
                val archive = app.contentResolver.openInputStream(uri).use {
                    ExtensionPackageReader.readPackage(checkNotNull(it) { "无法读取文件" }, locales())
                }
                val generation = packages.prepare(archive)
                val record = archive.record.copy(packageGeneration = generation)
                val previous = stored.extensions.firstOrNull { it.id == record.id }
                val updated = if (previous == null) record else record.copy(
                    pinned = previous.pinned, access = previous.access, sites = previous.sites, source = previous.source,
                    enabled = previous.enabled, userScriptsAllowed = previous.userScriptsAllowed)
                try { save(stored.copy(extensions = stored.extensions.filterNot { it.id == record.id } + updated)) }
                catch (error: Throwable) { packages.discard(record.id, generation); throw error }
                previous?.packageGeneration?.let { packages.discard(record.id, it) }
                "已保存完整扩展包，可在管理页设置启用状态"
            } catch (error: Exception) {
                report("EXTENSION_METADATA_IMPORT_FAILED", error)
                error.message?.takeIf { it.length <= 140 } ?: "扩展读取失败"
            }
            main.post { complete(message) }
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
