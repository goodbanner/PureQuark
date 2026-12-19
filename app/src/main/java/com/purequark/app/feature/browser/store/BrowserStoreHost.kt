package com.purequark.app.feature.browser.store

import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import com.purequark.app.feature.browser.internal.BrowserInternalTargets
import com.purequark.app.feature.extension.store.ExtensionStoreService
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.lang.reflect.Modifier
import java.util.UUID
import java.util.WeakHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/** Store APIs live only in real, non-private U4 tabs. Prompts are wakeups, never commands. */
internal class BrowserStoreHost(
    private val module: ModuleMain,
    private val targets: BrowserInternalTargets,
    private val service: ExtensionStoreService,
    private val tab: (View) -> Int?,
    private val asset: (String) -> String,
    private val networkTargets: BrowserStoreNetworkTargets? = null,
) : AutoCloseable {
    private class Registration(val store: String, val origin: String) {
        val token = UUID.randomUUID().toString().replace("-", "")
        val id = "purequark_store_${store}_$token"
    }
    private class Document(window: View, val registration: Registration, val url: String) {
        val window = WeakReference(window)
        var tab: Int? = null
        val epoch = UUID.randomUUID().toString()
        var document = ""
        var source = ""
        var queued = false
        var reading = false
        var again = false
        var serial = 0L
        val handled = LinkedHashSet<Int>()
        val pending = HashSet<Int>()
    }
    private val main = Handler(Looper.getMainLooper())
    private val privateMode = targets.sdk.getMethod("isPrivateBrowsingEnabled")
    private val destroyed = targets.window.getMethod("isDestroyed")
    private val registrations = BrowserStoreBridge.origins.map { Registration(it.key, it.value) }
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val windows = WeakHashMap<View, WeakReference<Any>>()
    private val documents = WeakHashMap<Any, Document>()
    private val clients = WeakHashMap<Any, WeakReference<Any>>()
    private val navigationStates = WeakHashMap<Any, String>()
    private var network: BrowserStoreNetworkHook? = null
    @Volatile private var core: Any? = null
    private var observer: AutoCloseable? = null
    @Volatile private var closed = false
    private var registrationSignature = ""
    // Quark 10.23.5+ initializes its UC core lazily. Calling Sdk2CoreHost.impl() synchronously
    // on the main thread during Application.onCreate blocks on an initialization signal that
    // has not arrived yet (main-thread deadlock -> launch timeout / black screen). Resolve the
    // singleton off the main thread, on demand, and never block the main thread waiting for it.
    private val registrationThread = Executors.newSingleThreadExecutor { r ->
        Thread(r, "PureQuark-StoreRegister").apply { isDaemon = true }
    }
    private val registrationScheduled = AtomicBoolean(false)
    private val sources by lazy {
        "self.__PQ_STORE_MOBILE_CSS=${JSONObject.quote(asset("chrome-store-mobile.css"))};\n" +
            "self.__PQ_EDGE_STORE_MOBILE_CSS=${JSONObject.quote(asset("edge-store-mobile.css"))};\n" +
            listOf("chrome-webstore.js", "edge-addons.js", "chrome-store-presentation.js", "edge-store-presentation.js", "store-branding.js").joinToString("\n", transform = asset)
    }
    private val version: String by lazy {
        runCatching {
            val instance = targets.sdk.classLoader!!.loadClass($$"com.uc.webview.export.extension.ICoreVersion$Instance")
                .getMethod("get").invoke(null) ?: return@runCatching ""
            instance.javaClass.getMethod("chromeVersion").invoke(instance)?.toString()
                ?.takeIf { it.matches(Regex("\\d+(?:\\.\\d+){3}")) }.orEmpty()
        }.getOrDefault("")
    }
    private val userAgent by lazy {
        val settings = targets.sdk.getMethod("getSettings")
        val read = settings.returnType.getMethod("getUserAgentString")
        val write = settings.returnType.getMethod("setUserAgentString", String::class.java)
        BrowserStoreUserAgent({ web -> read.invoke(settings.invoke(web)) as? String },
            { web, value -> write.invoke(settings.invoke(web), value) }, { version }) { status ->
            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_STORE_USER_AGENT_$status")
        }
    }
    private val viewport by lazy {
        val settings = targets.sdk.getMethod("getSettings")
        val type = settings.returnType
        val wide = type.getMethod("getUseWideViewPort")
        val setWide = type.getMethod("setUseWideViewPort", Boolean::class.javaPrimitiveType)
        val overview = type.getMethod("getLoadWithOverviewMode")
        val setOverview = type.getMethod("setLoadWithOverviewMode", Boolean::class.javaPrimitiveType)
        BrowserStoreViewport({ wide.invoke(settings.invoke(it)) as Boolean },
            { web, value -> setWide.invoke(settings.invoke(web), value) },
            { overview.invoke(settings.invoke(it)) as Boolean },
            { web, value -> setOverview.invoke(settings.invoke(web), value) })
    }

    fun install() {
        checkMain()
        try {
            val implementation = runCatching {
                targets.sdk.classLoader!!.loadClass("com.ucpro.feature.webwindow.webview.WebViewImpl")
            }.getOrNull()
            val clientMethods = BrowserStoreClientMethods.resolve(targets.sdk, implementation)
            clientMethods.forEach { method ->
                handles += module.hook(method).setId("purequark.store.client.${handles.size}")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        val result = chain.proceed()
                        val web = chain.thisObject
                        val client = chain.getArg(0)
                        if (web != null && client != null && (targets.client.isInstance(client) || targets.chrome.isInstance(client)))
                            clients[web] = WeakReference(client)
                        result
                    }
            }
            handles += module.hook(targets.windowLoad).setId("purequark.store.window_navigation")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val window = chain.thisObject as? View
                    val url = chain.getArg(0) as? String
                    if (window != null && url != null) targets.web(window)?.let { web ->
                        windows[window] = WeakReference(web)
                        beforeNavigation(web, url)
                    }
                    chain.proceed()
                }
            // Install consumption before registration: our protocol must never become a page dialog.
            val prompt = targets.chrome.declaredMethods.single { it.name == "onJsPrompt" && it.parameterCount == 5 }
            handles += module.hook(prompt).setId("purequark.store.prompt")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val message = chain.getArg(2) as? String ?: ""
                    if (!message.startsWith(BrowserStoreBridge.PREFIX)) chain.proceed() else {
                        val response = try {
                            wake(chain.thisObject, chain.getArg(0), chain.getArg(1) as? String ?: "", message)
                        } catch (error: Exception) {
                            report("PROMPT_REJECTED", error)
                            rejected("Store transport unavailable")
                        }
                        val result = chain.getArg(4)
                        if (result != null) try {
                            prompt.parameterTypes[4].getMethod("confirm", String::class.java).invoke(result, response)
                        } catch (error: Exception) {
                            report("PROMPT_CONFIRM_FAILED", error)
                            try { prompt.parameterTypes[4].getMethod("cancel").invoke(result) }
                            catch (cancel: Exception) { report("PROMPT_CANCEL_FAILED", cancel) }
                        }
                        true
                    }
                }
            // Defer native registration past Application.onCreate. The host initializes its UC
            // core on its own during startup; calling Sdk2CoreHost.impl() here on the main thread
            // used to block on an initialization signal that only arrives after onCreate returns
            // (Quark 10.23.5+ launch deadlock / black screen). Never do that on the main thread.
            scheduleRegister(1500)
            networkTargets?.let { targets ->
                try { network = BrowserStoreNetworkHook(module, targets).also { it.install() } }
                catch (error: Exception) { report("NETWORK_INSTALL_FAILED", error) }
            }
            observer = service.observe { envelope ->
                main.post {
                    if (closed) return@post
                    // Updated registrations give future first paint the latest installed state.
                    scheduleRegister(0)
                    documents.entries.toList().forEach { (web, document) -> send(web, document, envelope) }
                }
            }
            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_STORE_INSTALLED revision=2 timing=t0 world=main frame=top transport=prompt_queue clientHooks=${clientMethods.size} hostClientHooks=${clientMethods.count { it.declaringClass != targets.sdk }}")
        } catch (error: Throwable) {
            close()
            throw error
        }
    }

    /**
     * Resolve the UC core singleton on a private daemon thread, then register on the main
     * thread. Resolving Sdk2CoreHost.impl() on the main thread during Application.onCreate
     * deadlocks on Quark 10.23.5+ (its core init waits for a signal posted after onCreate).
     * Delaying and moving it off the main thread avoids the launch black screen.
     */
    private fun scheduleRegister(delayMs: Long) {
        if (closed || !registrationScheduled.compareAndSet(false, true)) return
        main.postDelayed({
            if (closed) { registrationScheduled.set(false); return@postDelayed }
            registrationThread.execute {
                var resolved = false
                try {
                    if (!closed) { resolveCore(); resolved = true }
                } catch (error: Throwable) {
                    report("CORE_RESOLVE_FAILED", error)
                }
                main.post {
                    try {
                        if (!closed && resolved) register()
                    } catch (error: Throwable) {
                        report("REGISTRATION_FAILED", error)
                    } finally {
                        registrationScheduled.set(false)
                    }
                }
            }
        }, delayMs)
    }

    /** Called only on registrationThread. The blocking impl() call must never run on main. */
    private fun resolveCore() {
        if (core == null) {
            core = checkNotNull(targets.sdk.classLoader!!
                .loadClass("com.uc.webview.export.extension.Sdk2CoreHost").getMethod("impl").invoke(null))
        }
    }

    private fun register() {
        // Script registration keeps its original main-thread semantics; only the blocking
        // impl() resolution was moved off the main thread via resolveCore().
        val native = core ?: return
        val update = native.javaClass.methods.single {
            it.name == "updateUserScript" && it.returnType == Void.TYPE &&
                    it.parameterTypes.contentEquals(arrayOf(String::class.java, HashMap::class.java))
        }.apply { isAccessible = true }
        val snapshot = service.snapshot()
        val signature = snapshot.getJSONArray("installed").toString()
        if (signature == registrationSignature) return
        for (registration in registrations) {
            val config = JSONObject().put("token", registration.token).put("store", registration.store)
                .put("installed", snapshot.getJSONArray("installed")).put("snapshot", snapshot)
                .put("version", version).put("incognito", false).put("mv2DeprecationStatus", "hard_disable")
                .put("webglStatus", "webgl_blocked").put("edgeCompatibility", true)
            val script = """
                (()=>{if(self!==top||location.origin!==${JSONObject.quote(registration.origin)})return;
                let admitted;try{admitted=JSON.parse(self.prompt(${JSONObject.quote(BrowserStoreBridge.PREFIX + registration.token + ":probe")},''));}catch(_){return;}
                if(!admitted||admitted.ok!==true)return;
                self.__PQ_STORE=$config;
                $sources
                })();
            """.trimIndent()
            // UC consumes and mutates this map. `frame` is singular in the native SDK parser.
            update.invoke(native, registration.id, hashMapOf<String, Any>(
                "script" to script, "white_list" to arrayListOf(registration.origin + "/*"),
                "black_list" to arrayListOf<String>(), "timing" to "t0", "frame" to "1", "isolate_js_context" to "0",
            ))
        }
        registrationSignature = signature
    }

    private fun wake(client: Any?, web: Any?, source: String, message: String): String {
        if (closed || web == null || Looper.myLooper() != Looper.getMainLooper()) return rejected("Store document is unavailable")
        val registration = registrations.firstOrNull { message.startsWith(BrowserStoreBridge.PREFIX + it.token + ":") }
            ?: return rejected("Invalid store transport")
        if (BrowserStoreBridge.origin(source) != registration.origin || privateMode.invoke(web) != false)
            return rejected("Store document is not allowed")
        val window = findWindow(client, web) ?: return notReady()
        if (destroyed.invoke(window) != false || targets.web(window) !== web) return rejected("Store tab is closed")
        // A newly created host window may become identifiable only at document t0.
        // Remember verified ownership before /unsupported recovery starts a new request.
        windows[window] = WeakReference(web)
        // The probe only admits early API registration; a pre-commit URL cannot authorize an operation.
        if (message == BrowserStoreBridge.PREFIX + registration.token + ":probe") return "{\"ok\":true,\"incognito\":false}"
        if (!BrowserStoreBridge.sameDocumentUrl(source, targets.url(web))) return notReady()
        val existing = documents[web]
        if (existing != null && (existing.registration !== registration || !BrowserStoreBridge.sameDocumentUrl(existing.url, source))) invalidate(web)
        val document = documents.getOrPut(web) { Document(window, registration, targets.url(web)) }
        document.source = source
        schedule(web, document)
        return "{\"ok\":true}"
    }

    fun observe(window: View, web: Any) {
        checkMain()
        val previous = windows.put(window, WeakReference(web))?.get()
        if (previous != null && previous !== web) { restoreUserAgent(previous); invalidate(previous) }
        if (privateMode.invoke(web) != false) restoreUserAgent(web)
        if (privateMode.invoke(web) != false || BrowserStoreBridge.origin(targets.url(web)) == null) invalidate(web)
        // Bootstrap normally wakes at t0; observe is only recovery for a URL commit racing that wakeup.
        documents[web]?.let { if (!current(web, it)) invalidate(web) else schedule(web, it) }
    }

    fun invalidate(web: Any) {
        checkMain()
        val document = documents.remove(web) ?: return
        document.serial++
        document.pending.clear()
        // Cancellation can dismiss permission UI; even a stale prompt must return before doing so.
        val id = document.tab
        val nonce = document.document
        if (id != null) main.post { service.cancelDocument(id,nonce) }
    }

    fun destroy(window: View) {
        windows.remove(window)?.get()?.let(::destroyWeb)
        documents.entries.filter { it.value.window.get() === window }.map { it.key }.forEach(::invalidate)
    }

    fun destroyWeb(web: Any) {
        restoreUserAgent(web)
        clients.remove(web)
        navigationStates.remove(web)
        invalidate(web)
    }

    fun beforeNavigation(web: Any, url: String, client: Any? = null) {
        checkMain()
        val normal = !closed && normalOwner(web, client)
        network?.navigate(web, url, normal, version)
        val origin = BrowserStoreBridge.origin(url)
        if (BrowserStoreUserAgent.requiresDesktop(url)) {
            val state = "origin=$origin normal=$normal private=${privateMode.invoke(web) != false} client=${(client ?: clients[web]?.get())?.javaClass?.name ?: "none"}"
            if (navigationStates.put(web, state) != state)
                module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_STORE_NAVIGATION $state")
        } else if (!url.startsWith("javascript:", true)) navigationStates.remove(web)
        try { userAgent.beforeNavigation(web, url, normal) }
        catch (error: Exception) { report("USER_AGENT_FAILED", error) }
        try { viewport.apply(web, url, normal) }
        catch (error: Exception) { report("VIEWPORT_FAILED", error) }
    }

    fun beforeHistoryNavigation(web: Any, offset: Int) {
        try {
            val history = targets.sdk.getMethod("copyBackForwardList").invoke(web) ?: return
            val type = targets.sdk.classLoader!!.loadClass("com.uc.webview.export.WebBackForwardList")
            val index = (type.getMethod("getCurrentIndex").invoke(history) as Int) + offset
            val size = type.getMethod("getSize").invoke(history) as Int
            if (index !in 0 until size) return
            val item = type.getMethod("getItemAtIndex", Int::class.javaPrimitiveType).invoke(history, index) ?: return
            val itemType = targets.sdk.classLoader!!.loadClass("com.uc.webview.export.WebHistoryItem")
            val url = itemType.getMethod("getUrl").invoke(item) as? String ?: return
            beforeNavigation(web, url)
        } catch (error: Exception) { report("USER_AGENT_HISTORY_FAILED", error) }
    }

    fun pageStarted(web: Any, url: String, client: Any?) {
        network?.navigate(web, url, !closed && normalOwner(web, client), version)
        try { userAgent.pageStarted(web, url, !closed && normalOwner(web, client)) }
        catch (error: Exception) { report("USER_AGENT_FAILED", error) }
        try { viewport.apply(web, url, !closed && normalOwner(web, client)) }
        catch (error: Exception) { report("VIEWPORT_FAILED", error) }
    }

    fun restoreUserAgent(web: Any) {
        network?.forget(web)
        try { userAgent.restore(web) }
        catch (error: Exception) { report("USER_AGENT_RESTORE_FAILED", error) }
        try { viewport.restore(web) }
        catch (error: Exception) { report("VIEWPORT_RESTORE_FAILED", error) }
    }

    private fun normalOwner(web: Any, client: Any?): Boolean = privateMode.invoke(web) == false &&
            findWindow(client ?: clients[web]?.get(), web)?.let { destroyed.invoke(it) == false && targets.web(it) === web } == true

    private fun current(web: Any, document: Document): Boolean = runCatching { !closed && documents[web] === document &&
            privateMode.invoke(web) == false && document.window.get()?.let {
                destroyed.invoke(it) == false && targets.web(it) === web
            } == true && BrowserStoreBridge.sameDocumentUrl(document.url, targets.url(web)) &&
            BrowserStoreBridge.sameDocumentUrl(document.source, targets.url(web)) }.getOrDefault(false)

    private fun schedule(web: Any, document: Document) {
        if (document.reading) { document.again = true; return }
        if (document.queued) return
        document.queued = true
        val reference = WeakReference(web)
        main.post {
            document.queued = false
            reference.get()?.let { if (current(it, document)) drain(it, document) }
        }
    }

    private fun drain(web: Any, document: Document) {
        if (!current(web, document)) return
        if (document.reading) { document.again = true; return }
        document.reading = true
        // Resolving/publishing a tab may wake extension runtimes, so it must happen after prompt returns.
        if (document.tab == null) document.tab = document.window.get()?.let(tab)
        if (document.tab == null || !current(web, document)) { document.reading = false; return }
        val serial = ++document.serial
        val reference = WeakReference(web)
        try {
            targets.evaluate(web, BrowserStoreBridge.drain(document.registration.token)) { raw -> main.post {
                val owner = reference.get() ?: return@post
                if (document.serial != serial || !current(owner, document)) return@post
                document.reading = false
                val queue = BrowserStoreBridge.queue(raw, document.registration.store)
                if (queue != null && BrowserStoreBridge.sameDocumentUrl(queue.url, targets.url(owner)) &&
                    BrowserStoreBridge.sameDocumentUrl(queue.url, document.source)) {
                    if (document.document.isEmpty()) document.document = queue.document
                    if (document.document != queue.document) { invalidate(owner); return@post }
                    queue.requests.forEach { request -> dispatch(owner, document, request) }
                }
                if (document.again) { document.again = false; schedule(owner, document) }
            } }
            main.postDelayed({
                val owner = reference.get() ?: return@postDelayed
                if (document.serial == serial && document.reading && current(owner, document)) {
                    document.reading = false
                    document.serial++
                    if (document.again) { document.again = false; schedule(owner, document) }
                }
            }, 3000)
        } catch (error: Exception) {
            document.reading = false
            report("DRAIN_FAILED", error)
        }
    }

    private fun dispatch(web: Any, document: Document, request: BrowserStoreBridge.Request) {
        if (!current(web, document) || !document.handled.add(request.id)) return
        if (document.handled.size > 4096) { invalidate(web); return }
        if (document.pending.size >= 64) {
            send(web, document, JSONObject().put("id", request.id).put("ok", false).put("error", "Too many store requests"))
            return
        }
        if (request.operation == "connect") {
            send(web, document, JSONObject().put("id", request.id).put("ok", true).put("snapshot", service.snapshot()))
            return
        }
        document.pending += request.id
        val reference = WeakReference(web)
        val epoch = document.epoch
        try {
            service.dispatch(request.id, request.operation, request.args, document.registration.origin, document.tab, document.document) { response ->
                main.post {
                    val owner = reference.get() ?: return@post
                    if (document.epoch != epoch || !current(owner, document) || !document.pending.remove(request.id)) return@post
                    send(owner, document, response)
                }
            }
        } catch (error: Exception) {
            document.pending.remove(request.id)
            report("DISPATCH_FAILED", error)
            send(web, document, JSONObject().put("id", request.id).put("ok", false).put("error", "Store operation failed"))
        }
    }

    private fun send(web: Any, document: Document, envelope: JSONObject) {
        if (document.document.isEmpty() || !current(web, document)) return
        try { targets.evaluate(web, BrowserStoreBridge.receive(document.registration.token, document.document, document.url, envelope)) }
        catch (error: Exception) { report("RESPONSE_FAILED", error) }
    }

    private fun findWindow(client: Any?, web: Any): View? {
        windows.entries.firstOrNull { it.value.get() === web && targets.web(it.key) === web }?.key?.let { return it }
        generateSequence((web as? View)?.parent) { it.parent }.filterIsInstance<View>()
            .firstOrNull { targets.window.isInstance(it) && targets.web(it) === web }?.let { return it }
        if (client == null) return null
        // Same host ownership check as internal tabs; never admit a diagnostic/background WebView.
        return generateSequence<Class<*>>(client.javaClass) { it.superclass }.take(8)
            .flatMap { it.declaredFields.asSequence() }.filterNot { Modifier.isStatic(it.modifiers) }
            .firstNotNullOfOrNull { field -> runCatching {
                field.isAccessible = true
                (field.get(client)?.takeIf(targets.window::isInstance) as? View)?.takeIf { targets.web(it) === web }
            }.getOrNull() }
    }

    private fun rejected(message: String): String = JSONObject().put("ok", false).put("error", message).toString()
    private fun notReady(): String = "{\"ok\":false,\"error\":\"Store URL is not committed\",\"code\":\"NOT_READY\"}"
    private fun report(kind: String, error: Throwable) = module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_STORE_$kind", error)
    private fun checkMain() { check(Looper.myLooper() == Looper.getMainLooper()) }

    override fun close() {
        checkMain()
        if (closed) return
        closed = true
        network?.close(); network = null
        try { userAgent.close() } catch (error: Exception) { report("USER_AGENT_RESTORE_FAILED", error) }
        try { viewport.close() } catch (error: Exception) { report("VIEWPORT_RESTORE_FAILED", error) }
        documents.keys.toList().forEach(::invalidate)
        observer?.close(); observer = null
        // Residual page retries must still be consumed after script removal or partial installation.
        // The dormant hook holds application objects and weak tabs only, and rejects every request.
        core?.let { native ->
            val remove = native.javaClass.methods.singleOrNull {
                it.name == "removeUserScript" && it.parameterTypes.contentEquals(arrayOf(String::class.java))
            }?.apply { isAccessible = true }
            registrations.forEach { registration ->
                try { remove?.invoke(native, registration.id) }
                catch (error: Exception) { report("REGISTRATION_REMOVE_FAILED", error) }
            }
        }
        windows.clear()
        clients.clear()
        navigationStates.clear()
    }
}
