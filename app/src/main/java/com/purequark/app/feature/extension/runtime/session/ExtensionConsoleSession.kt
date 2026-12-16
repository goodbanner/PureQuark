package com.purequark.app.feature.extension.runtime.session

import android.content.Context
import android.content.pm.ApplicationInfo
import android.os.Handler
import android.os.Looper
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.metadata.ExtensionLocaleResolver
import com.purequark.app.feature.extension.packageio.ExtensionPackageStore
import com.purequark.app.feature.extension.resource.ExtensionResourcePath
import com.purequark.app.feature.extension.resource.ExtensionResourceServer
import com.purequark.app.feature.extension.runtime.storage.ExtensionLocalStorage
import com.purequark.app.feature.extension.runtime.messaging.ExtensionSessionMailbox
import com.purequark.app.feature.browser.runtime.ExtensionBackgroundView
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.runtime.userscript.ExtensionUserScriptHost
import com.purequark.app.feature.extension.runtime.userscript.ExtensionUserScriptRegistry
import com.purequark.app.hook.ModuleMain
import org.json.JSONObject
import com.purequark.app.feature.extension.runtime.network.ExtensionNetworkRequests
import java.io.File
import java.util.Locale
import java.util.concurrent.Executors

/** A process manager owns this backend; closing a console page only detaches its client. */
internal class ExtensionConsoleSession(private val report: (String) -> Unit) : AutoCloseable {
    private val io = Executors.newSingleThreadExecutor { task -> Thread(task, "PureQuark-ExtensionConsole").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false
    private var server: ExtensionResourceServer? = null
    @Volatile private var network: ExtensionNetworkRequests? = null
    private var mailbox: ExtensionSessionMailbox? = null
    private var backgroundView: ExtensionBackgroundView? = null
    private var userScripts: ExtensionUserScriptHost? = null
    @Volatile private var policy = ExtensionUiState()
    @Volatile private var backendPath = ""
    @Volatile private var extensionId: String? = null
    @Volatile private var documents: ExtensionConsoleAssets? = null
    @Volatile var actions: com.purequark.app.feature.extension.runtime.action.ExtensionActionState? = null
        private set
    var actionChanged: () -> Unit = {}
    fun actionClick(tab: JSONObject) { checkNotNull(mailbox).browserEvent("action.onClicked", tab) }
    fun popup(document: String): String = checkNotNull(server).base + checkNotNull(documents).open(document, popup = true)
    fun releasePopup(url: String) {
        val ticket=url.substringAfter("_pq/pages/").substringBefore('/')
        mailbox?.detachPage(ticket);documents?.release(ticket)
    }
    @Volatile private var navigationRules: com.purequark.app.feature.extension.runtime.navigation.ExtensionNavigationRules? = null
    fun navigation(url: String, tab: Int, method: String): String? = if (networkAllowed()) navigationRules?.decide(url, tab, method) else null
    fun page(document: String): String = checkNotNull(server).base + checkNotNull(documents).open(document)

    fun start(context: Context, module: ModuleMain, record: ExtensionRecord, packages: ExtensionPackageStore,
              initialPolicy: ExtensionUiState,
              startup: Boolean = false,
              ready: (Result<String>) -> Unit) {
        policy = initialPolicy
        var scriptTemplate = ""
        io.execute {
            val result = runCatching {
                check(ExtensionSessionLease.acquire(record.id, this, waitForClosing = true)) {
                    "该扩展已有验证会话，请先关闭原控制台标签页或验证弹窗"
                }
                extensionId = record.id
                if (closed) { ExtensionSessionLease.closing(record.id, this); error("控制台已关闭") }
                val generation = checkNotNull(record.packageGeneration) { "请重新导入完整扩展包" }
                val manifest = packages.manifest(record.id, generation)
                val action = manifest.optJSONObject("action") ?: manifest.optJSONObject("browser_action") ?: manifest.optJSONObject("page_action")
                val page = record.options?.let(ExtensionResourcePath::entry)
                    ?: action?.optString("default_popup")?.let(com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress::parse)?.path
                    ?: "_pq-host.html"
                check(manifest.optInt("manifest_version") == 3) { "目前仅支持验证 MV3 后台" }
                val background = manifest.optJSONObject("background")
                check(background?.optString("type") != "module") { "暂不支持 module 后台" }
                val worker = if(background==null)"" else checkNotNull(ExtensionResourcePath.entry(background.getString("service_worker")))
                check((worker.isEmpty() || packages.resource(record.id, generation, worker) != null) &&
                    (page == "_pq-host.html" || packages.resource(record.id, generation, page) != null))
                val info = ApplicationInfo(module.moduleApplicationInfo).apply {
                    publicSourceDir = sourceDir; splitPublicSourceDirs = splitSourceDirs
                }
                val assets = context.packageManager.getResourcesForApplication(info).assets
                val sources = listOf("extension-runtime.js", "extension-console.js", "extension-ports.js",
                    "extension-message-router.js", "extension-page-transport.js", "extension-background-host.js",
                    "extension-session-client.js", "extension-diagnostics.js", "extension-offscreen-host.js",
                    "extension-offscreen-runtime.js", "extension-offscreen-transport.js", "extension-user-scripts-api.js",
                    "extension-user-script-document.js", "extension-network.js").associateWith { name ->
                    assets.open("extension_runtime/$name").bufferedReader().use { it.readText() }
                }
                val language = Locale.getDefault().toLanguageTag()
                val candidates = ExtensionLocaleResolver.candidates(listOf(Locale.getDefault()), manifest.optString("default_locale"))
                val messages = JSONObject()
                for (name in candidates.asReversed()) {
                    packages.resource(record.id, generation, "_locales/$name/messages.json")?.let { file ->
                        val catalog = JSONObject(file.readText())
                        catalog.keys().forEach { key -> messages.put(key.lowercase(Locale.ROOT), catalog.get(key)) }
                    }
                }
                for (key in listOf("name", "short_name", "description")) {
                    val raw = manifest.optString(key)
                    if (raw.isNotEmpty()) manifest.put(key, Regex("__MSG_([A-Za-z0-9_@]+)__", RegexOption.IGNORE_CASE).replace(raw) { match ->
                        messages.optJSONObject(match.groupValues[1].lowercase(Locale.ROOT))?.optString("message") ?: match.value
                    })
                }
                scriptTemplate = sources.getValue("extension-user-script-document.js")
                val hasUserScripts=record.permissions.contains("userScripts")
                val config = JSONObject().put("id", record.id).put("manifest", manifest).put("messages", messages).put("userScripts", hasUserScripts)
                    .put("language", language).put("background", worker).put("network", true)
                config.put("readinessMessage", com.purequark.app.feature.extension.adapter.ExtensionCompatibility.readinessMessage(record.id))
                val lifecycle = JSONObject().put("startup", startup)
                record.install?.event?.let { reason -> lifecycle.put("installed", JSONObject().put("reason",reason)
                    .put("previousVersion",record.install.previousVersion)) }
                config.put("lifecycle", lifecycle)
                val documents = ExtensionConsoleAssets(packages, record.id, generation, config, sources, page)
                this.documents = documents
                val actions = com.purequark.app.feature.extension.runtime.action.ExtensionActionState(manifest, record.name, documents::validate) {
                    main.post { if (!closed) actionChanged() }
                }
                this.actions = actions
                val rules = com.purequark.app.feature.extension.runtime.navigation.ExtensionNavigationRules(record.hosts)
                navigationRules = rules
                backendPath = "_pq/${documents.hostKey}/backend.html"
                val transport = ExtensionSessionMailbox(documents.hostKey, page, ExtensionProcessSessions.tabs, report)
                mailbox = transport
                transport.bindLifecycle { main.post { if (!closed) ExtensionProcessSessions.lifecycleDelivered(record.id,generation) } }
                transport.bindIdentity(record.id)
                transport.bindPages(documents::valid)
                transport.bindBrowser { method, argument ->
                    check(!closed && networkAllowed()) { "Extension is disabled" }
                    if (method.startsWith("action.")) {
                        if (argument.has("tabId")) check(ExtensionProcessSessions.tabs.get(argument.getInt("tabId"), record.id) != null) { "Tab unavailable" }
                        actions.handle(method.substringAfter('.'), argument)
                    }
                    else if (method.startsWith("declarativeNetRequest.")) {
                        check(record.permissions.any { it in setOf("declarativeNetRequest", "declarativeNetRequestWithHostAccess") }) { "Missing declarativeNetRequest permission" }
                        rules.handle(method.substringAfter('.'), argument)
                    }
                    else {
                        val task = java.util.concurrent.FutureTask {
                            check(!closed && networkAllowed())
                            val browser = checkNotNull(ExtensionProcessSessions.browser.get()) { "Browser adapter unavailable" }
                            com.purequark.app.feature.extension.runtime.tabs.ExtensionTabOperations(ExtensionProcessSessions.tabs, browser, documents::validate)
                                .execute(record.id, method, argument)
                        }
                        main.post(task)
                        try { task.get(8, java.util.concurrent.TimeUnit.SECONDS) }
                        catch (error: java.util.concurrent.TimeoutException) { task.cancel(false); throw error }
                    }
                }
                val registrations = ExtensionUserScriptRegistry({ name ->
                    packages.resource(record.id, generation, name)?.takeIf { it.length() <= 2L * 1024 * 1024 }?.readText()
                }, { scripts, world ->
                    val latch = java.util.concurrent.CountDownLatch(1)
                    val pending = java.util.concurrent.atomic.AtomicBoolean(true)
                    var failure: Exception? = null
                    main.post {
                        if (pending.compareAndSet(true, false)) {
                            try { check(!closed); checkNotNull(userScripts).configure(scripts, world) }
                            catch (error: Exception) { failure = error }
                            finally {
                                latch.countDown()
                                main.postDelayed({ if (!closed) ExtensionProcessSessions.refreshDocuments() }, 350)
                            }
                        }
                    }
                    if (!latch.await(8, java.util.concurrent.TimeUnit.SECONDS)) { pending.set(false); error("UC script commit timed out") }
                    failure?.let { throw it }
                }, { event -> report("USERSCRIPT_$event") })
                transport.bindUserScripts { method, argument ->
                    val operation = io.submit<Any> { check(!closed); registrations.handle(method, argument) }
                    try { operation.get(10, java.util.concurrent.TimeUnit.SECONDS) }
                    catch (error: java.util.concurrent.TimeoutException) { operation.cancel(false); throw error }
                }
                val requests = ExtensionNetworkRequests(record.hosts, record.permissions, report)
                requests.bindCookies(object : com.purequark.app.feature.extension.runtime.network.ExtensionCookieStore {
                    private fun store() = checkNotNull(ExtensionProcessSessions.browser.get()?.cookies) { "Browser cookie store unavailable" }
                    override fun get(url: String): String? = store().get(url)
                    override fun set(url: String, cookie: String) = store().set(url, cookie)
                })
                synchronized(this) {
                    if (closed) { requests.close(); error("控制台已关闭") }
                    network = requests
                }
                requests.policy(networkAllowed())
                ExtensionResourceServer({ packages.resource(record.id, generation, it) }, documents::generated,
                    ExtensionLocalStorage(File(context.filesDir, "purequark_extensions/storage"), record.id), report).also {
                    it.bindSession(transport::handle)
                    it.bindNetwork(requests::handle)
                    requests.bindEvents(it.origin, transport::browserEvent)
                }
            }
            synchronized(this) {
                result.getOrNull()?.let { value -> server = value; if (closed) value.close() }
            }
            main.post {
                if (closed) { result.getOrNull()?.close(); return@post }
                result.fold({ value ->
                    try {
                        if(record.permissions.contains("userScripts")) {
                            userScripts = ExtensionUserScriptHost(context.classLoader, record.id, scriptTemplate, checkNotNull(mailbox)) { event -> report("USERSCRIPT_$event") }
                            userScripts?.policy(policy)
                        }
                        backgroundView = ExtensionBackgroundView(context, context.classLoader, value.base + backendPath)
                        report("OPEN original=true owner=process worker=dedicated_not_service_worker network=host_permissions_bounded navigation=main_frame_rules pages=package_document")
                        ready(Result.success(value.base + "_pq/console.html"))
                    } catch (error: Exception) { ready(Result.failure(error)) }
                }, { error -> report("FAILED type=${error.javaClass.simpleName}"); ready(Result.failure(error)) })
            }
        }
    }
    private fun networkAllowed(): Boolean = policy.extensions.firstOrNull { it.id == extensionId }?.let {
        com.purequark.app.feature.extension.runtime.ExtensionRuntime.canEnable(policy, it) && it.enabled
    } == true
    fun policy(value: ExtensionUiState) { policy = value; network?.policy(networkAllowed()); userScripts?.policy(value) }
    fun observe(web: Any, tab: Int) { userScripts?.observe(web, tab) }
    fun invalidate(web: Any) { userScripts?.invalidate(web) }
    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
            documents = null; actions = null; actionChanged = {}; navigationRules = null
            network?.close(); network = null
            server?.close()
        }
        try { userScripts?.close() } catch (error: Exception) { report("USERSCRIPT_CLOSE_FAILED type=${error.javaClass.simpleName}") }
        userScripts = null
        try { backgroundView?.close() } catch (error: Exception) { report("VIEW_CLOSE_FAILED type=${error.javaClass.simpleName}") }
        backgroundView = null
        mailbox?.close(); mailbox = null
        extensionId?.let { ExtensionSessionLease.closing(it, this) }
        io.execute {
            val value = synchronized(this) { server.also { server = null } }
            mailbox?.close(); mailbox = null
            value?.close()
            if (value?.awaitStopped() == false) report("CLOSE_WAIT timedOut=true")
            extensionId?.let { ExtensionSessionLease.release(it, this) }; extensionId = null
        }
        io.shutdown()
        report("CLOSED")
    }
}
