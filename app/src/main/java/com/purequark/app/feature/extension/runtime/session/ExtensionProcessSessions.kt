package com.purequark.app.feature.extension.runtime.session

import android.content.Context
import android.os.Looper
import android.util.Log
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.runtime.ExtensionRuntime
import com.purequark.app.feature.extension.runtime.tabs.ExtensionTabRegistry
import com.purequark.app.hook.ModuleMain
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** The catalog owns enablement. Console tabs are clients, never the backend's lifetime owner. */
internal object ExtensionProcessSessions {
    private data class Entry(val generation: String, val session: ExtensionConsoleSession,
                             val waiting: MutableList<(Result<String>) -> Unit> = mutableListOf(), var url: String? = null)
    private val entries = mutableMapOf<String, Entry>()
    private val failed = mutableMapOf<String, String>()
    private val documents = WeakHashMap<Any, Int>()
    private val actionObservers = linkedSetOf<() -> Unit>()
    private var initialCatalog = true
    private val startup = mutableSetOf<String>()
    fun lifecycleDelivered(id: String, generation: String) {
        checkMain(); repository.get()?.acknowledgeEvent(id,generation)
    }
    fun observeActions(observer: () -> Unit): AutoCloseable {
        checkMain(); actionObservers += observer
        return AutoCloseable { checkMain(); actionObservers -= observer }
    }
    private fun changedActions() { actionObservers.toList().forEach { it() } }
    fun action(id: String, tab: Int?): org.json.JSONObject? { checkMain();return entries[id]?.session?.actions?.snapshot(tab) }
    fun activate(id: String, tab: Int): String? {
        checkMain()
        check(repository.get()?.state?.extensions?.any { it.id==id&&it.enabled }==true) { "扩展已停用" }
        val entry = checkNotNull(entries[id]) { "扩展后台尚未就绪" }
        val state = checkNotNull(entry.session.actions).snapshot(tab)
        check(state.optBoolean("available")) { "此扩展未提供工具栏操作" }
        check(state.optBoolean("enabled")) { "扩展已停用此页面的工具栏操作" }
        val current = checkNotNull(tabs.get(tab, id)) { "当前标签不可用" }
        val popup = state.optString("popup")
        module?.record(Log.INFO,ModuleMain.TAG,"EXTENSION_ACTION_ACTIVATE type=${if(popup.isEmpty())"event" else "popup"} tab=$tab")
        if (popup.isNotEmpty()) return entry.session.popup(popup)
        entry.session.actionClick(current); return null
    }
    fun releasePopup(id: String, url: String) { checkMain(); entries[id]?.session?.releasePopup(url) }
    // BrowserFeature owns the repository; Android owns the application context.
    private var repository = WeakReference<ExtensionRepository>(null)
    private var context = WeakReference<Context>(null)
    private var module: ModuleMain? = null
    var browser = WeakReference<com.purequark.app.feature.extension.runtime.tabs.ExtensionBrowserService>(null)
    fun navigation(url: String, tab: Int, method: String): String? {
        checkMain()
        return entries.values.firstNotNullOfOrNull { it.session.navigation(url, tab, method) }
    }
    fun page(id: String, document: String): String {
        checkMain()
        return checkNotNull(entries[id]) { "Extension backend unavailable" }.session.page(document)
    }
    val tabs = ExtensionTabRegistry { event ->
        if(event.startsWith("REMOVED tab=")) event.substringAfter("REMOVED tab=").substringBefore(' ').toIntOrNull()?.let { id ->
            entries.values.forEach { it.session.actions?.removeTab(id) }
        }
        module?.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TABS_$event revision=1")
    }

    fun bind(context: Context, repository: ExtensionRepository, owner: ModuleMain) {
        checkMain(); module = owner; this.context = WeakReference(context.applicationContext ?: context)
        if (this.repository.get() == null) {
            this.repository = WeakReference(repository)
            repository.observe(::reconcile)
        }
    }
    fun acquire(context: Context, owner: ModuleMain, record: ExtensionRecord, repository: ExtensionRepository,
                ready: (Result<String>) -> Unit) {
        checkMain(); bind(context, repository, owner)
        val current = repository.state.extensions.firstOrNull { it.id == record.id && it.packageGeneration == record.packageGeneration }
        if (current == null || !current.enabled || !ExtensionRuntime.canEnable(repository.state, current)) {
            ready(Result.failure(IllegalStateException("请先启用扩展、开启开发者模式，并确认完整扩展包未变更"))); return
        }
        failed.remove(current.id)
        start(current, ready)
    }
    private fun start(record: ExtensionRecord, ready: ((Result<String>) -> Unit)? = null) {
        val repo = checkNotNull(repository.get())
        val owner = checkNotNull(module)
        val generation = checkNotNull(record.packageGeneration)
        val existing = entries[record.id]
        if (existing != null) {
            if (ready != null) {
                val url = existing.url
                if (url != null) ready(Result.success(url)) else existing.waiting.add(ready)
            }
            return
        }
        val session = ExtensionConsoleSession { event -> owner.record(Log.INFO, ModuleMain.TAG, "EXTENSION_PROCESS_$event revision=2") }
        session.actionChanged = ::changedActions
        val entry = Entry(generation, session)
        ready?.let { entry.waiting += it }; entries[record.id] = entry
        owner.record(Log.INFO, ModuleMain.TAG, "EXTENSION_PROCESS_START reason=enabled revision=2")
        session.start(checkNotNull(context.get()), owner, record, repo.packages, repo.state, startup.remove(record.id)) started@{ result ->
            if (entries[record.id] !== entry) return@started
            result.onSuccess { entry.url = it; refreshDocuments(); changedActions() }
            if (result.isFailure) {
                failed[record.id] = generation; entries.remove(record.id); session.close()
                owner.record(Log.WARN, ModuleMain.TAG, "EXTENSION_PROCESS_START_FAILED type=${result.exceptionOrNull()?.javaClass?.simpleName} revision=2")
            }
            val callbacks = entry.waiting.toList(); entry.waiting.clear(); callbacks.forEach { it(result) }
        }
    }
    fun observe(web: Any, tab: Int) { checkMain(); documents[web] = tab; entries.values.toList().forEach { it.session.observe(web, tab) } }
    fun invalidate(web: Any) { checkMain(); documents.remove(web); entries.values.toList().forEach { it.session.invalidate(web) } }
    fun refreshDocuments() {
        checkMain()
        documents.toMap().forEach { (web, tab) -> entries.values.toList().forEach { it.session.observe(web, tab) } }
    }
    private fun reconcile(state: ExtensionUiState) {
        checkMain(); if (state.loading) return
        if (initialCatalog) { initialCatalog=false; startup.addAll(state.extensions.filter { it.enabled && it.install?.event == null }.map { it.id }) }
        failed.keys.toList().forEach { id ->
            val record = state.extensions.firstOrNull { it.id == id }
            if (record?.enabled != true || record.packageGeneration != failed[id] || !ExtensionRuntime.canEnable(state, record)) failed.remove(id)
        }
        entries.keys.toList().forEach { id ->
            val record = state.extensions.firstOrNull { it.id == id }
            when {
                record == null || record.packageGeneration != entries[id]?.generation -> stop(id, "package_changed")
                !record.enabled -> stop(id, "extension_disabled")
                !ExtensionRuntime.canEnable(state, record) -> stop(id, "runtime_disabled")
                else -> entries[id]?.session?.policy(state)
            }
        }
        state.extensions.filter { it.enabled && ExtensionRuntime.canEnable(state, it) && failed[it.id] != it.packageGeneration }
            .forEach { start(it) }
        refreshDocuments()
    }
    private fun stop(id: String, reason: String) {
        val entry = entries.remove(id) ?: return
        entry.session.close()
        changedActions()
        val callbacks = entry.waiting.toList(); entry.waiting.clear()
        callbacks.forEach { it(Result.failure(IllegalStateException("扩展后台已停止"))) }
        module?.record(Log.INFO, ModuleMain.TAG, "EXTENSION_PROCESS_STOP reason=$reason revision=2")
    }
    private fun checkMain() { check(Looper.myLooper() == Looper.getMainLooper()) }
}
