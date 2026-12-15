package com.purequark.app.feature.browser.internal

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.util.Log
import android.view.View
import com.purequark.app.feature.extension.data.ExtensionRepository
import com.purequark.app.feature.extension.importer.ExtensionImportCoordinator
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.extension.ExtensionManagerHost
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Hooks are selective to one exact internal origin; ordinary tabs keep their original clients. */
internal class BrowserInternalTabs(
    private val module: ModuleMain,
    private val targets: BrowserInternalTargets,
    private val repository: ExtensionRepository,
    private val importer: ExtensionImportCoordinator,
    private val document: () -> String,
) {
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val sessions = WeakHashMap<View, ExtensionManagerHost>()
    private val pendingRecovery = WeakHashMap<View, BrowserInternalRoute>()
    private val controllers = mutableListOf<WeakReference<Any>>()
    private var opening = false
    fun route(window: View): BrowserInternalRoute? = sessions[window]?.address

    fun install() {
        try {
            for (constructor in targets.controller.declaredConstructors) hook(constructor) { chain ->
                val result = chain.proceed()
                chain.thisObject?.let(::remember)
                result
            }
            hook(targets.controller.getMethod("onMessage", Int::class.javaPrimitiveType, android.os.Message::class.java)) { chain ->
                chain.thisObject?.let(::remember); chain.proceed()
            }
            hook(targets.routeLoad) { chain ->
                chain.thisObject?.let(::remember)
                val parameters = chain.getArg(0)
                val route = parameters?.let { BrowserInternalRoute.parse(targets.parameterUrl.get(it) as? String) }
                if (route == null) chain.proceed() else {
                    val owner = checkNotNull(chain.thisObject)
                    val current = targets.controller.getMethod("getCurrentWebWindow").invoke(owner) as? View
                    val sameDocument = current?.let {
                        targets.window.getMethod("getUrlLoadParam").invoke(it) === parameters ||
                                BrowserInternalRoute.parse(targets.windowUrl.invoke(it) as? String) != null
                    } == true
                    if (current != null && sameDocument) load(current, route)
                    else openWithController(owner, route)
                    null
                }
            }
            hook(targets.searchSubmission) { chain ->
                val parameters = chain.getArg(0)
                val route = parameters?.let { BrowserInternalRoute.parse(targets.searchText.get(it) as? String) }
                if (route == null) chain.proceed() else {
                    val ownerWindow = chain.getArg(1) as? View
                    val controller = ownerWindow?.let(targets::controller)
                        ?: controllers.asReversed().firstNotNullOfOrNull { it.get() }
                    if (controller == null) chain.proceed() else {
                        targets.parameterUrl.set(parameters, route.url)
                        openWithController(controller, route)
                        true
                    }
                }
            }
            hook(targets.windowLoad) { chain ->
                val window = chain.thisObject as? View
                val route = BrowserInternalRoute.parse(chain.getArg(0) as? String)
                if (window != null && route != null) { load(window, route); null }
                else { window?.let { release(it, clearRecovery = true) }; chain.proceed() }
            }
            // Handles host-provided HTML (restore/new-tab parameters) through the same token-bound document.
            hook(targets.loadDocument) { chain ->
                val window = chain.thisObject as? View
                val route = BrowserInternalRoute.parse(chain.getArg(0) as? String)
                if (window != null && route != null && !targets.loadingDocument) { load(window, route); null }
                else chain.proceed()
            }
            hook(targets.window.getMethod("reload")) { chain ->
                val window = chain.thisObject as? View
                val route = window?.let { BrowserInternalRoute.parse(targets.windowUrl.invoke(it) as? String) }
                if (window != null && route != null) {
                    sessions[window]?.reload() ?: load(window, route)
                    null
                } else chain.proceed()
            }
            for ((method, backward) in listOf("goBack" to true, "goForward" to false)) {
                hook(targets.window.getMethod(method)) { chain ->
                    val session = sessions[chain.thisObject]
                    if (session != null && if (backward) session.handlesBack else session.handlesForward) {
                        if (backward) session.goBack() else session.goForward()
                        null
                    } else chain.proceed()
                }
            }
            for ((method, backward) in listOf("canGoBack" to true, "canGoForward" to false)) {
                hook(targets.window.getMethod(method)) { chain ->
                    val session = sessions[chain.thisObject]
                    if (session != null && if (backward) session.handlesBack else session.handlesForward) true
                    else chain.proceed()
                }
            }
            hook(targets.window.getMethod("destroy")) { chain ->
                (chain.thisObject as? View)?.let(::release); chain.proceed()
            }
            val request = targets.client.declaredMethods.single {
                it.name == "shouldOverrideUrlLoading" && it.parameterCount == 2 &&
                        it.parameterTypes[1].name == "com.uc.webview.export.WebResourceRequest"
            }
            hook(request) { chain ->
                val web = chain.getArg(0)
                val input = chain.getArg(1)
                val mainFrame = input?.let { request.parameterTypes[1].getMethod("isForMainFrame").invoke(it) } != false
                val uri = input?.let { request.parameterTypes[1].getMethod("getUrl").invoke(it)?.toString() }
                val route = BrowserInternalRoute.parse(uri)
                if (!mainFrame) chain.proceed()
                else if (web == null || route == null) {
                    if (web != null && uri != null && !uri.startsWith("javascript:", true)) releaseWeb(web)
                    chain.proceed()
                } else {
                    val window = findWindow(chain.thisObject, web)
                    if (window == null) chain.proceed() else {
                        window.post { load(window, route) }
                        true
                    }
                }
            }
            val started = targets.client.methods.single { it.name == "onPageStarted" && it.parameterCount == 3 }
            hook(started) { chain ->
                val web = chain.getArg(0)
                val url = chain.getArg(1) as? String
                val route = BrowserInternalRoute.parse(url)
                // loadDataWithBaseURL may report its temporary data document before
                // committing the supplied history URL. The prompt gate stays closed
                // until getUrl() is an exact internal address.
                if (web != null && route == null && !url.isNullOrEmpty() &&
                    url != "about:blank" && !url.startsWith("data:", true)) releaseWeb(web)
                else if (web != null && route != null && sessions.values.none { it.owns(web) }) {
                    findWindow(chain.thisObject, web)?.let { window -> window.post { load(window, route) } }
                }
                chain.proceed()
            }
            val prompt = targets.chrome.declaredMethods.single { it.name == "onJsPrompt" && it.parameterCount == 5 }
            hook(prompt) { chain ->
                val web = chain.getArg(0)
                val source = chain.getArg(1) as? String ?: ""
                val message = chain.getArg(2) as? String ?: ""
                if (!message.startsWith(BrowserInternalPromptPolicy.PREFIX)) chain.proceed() else {
                    // PROTECTIVE hooks otherwise fall back to the native prompt on an exception.
                    // Consume our protocol even when its session/token has already expired.
                    val response = try { managerPrompt(chain.thisObject, web, source, message) }
                    catch (error: Exception) {
                        module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_TAB_PROMPT_FAILED", error)
                        BrowserInternalPromptPolicy.REJECTED
                    }
                    val result = chain.getArg(4)
                    if (result != null) try {
                        prompt.parameterTypes[4].getMethod("confirm", String::class.java).invoke(result, response)
                    } catch (error: Exception) {
                        module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_TAB_PROMPT_CONFIRM_FAILED", error)
                        try { prompt.parameterTypes[4].getMethod("cancel").invoke(result) }
                        catch (cancelError: Exception) {
                            module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_TAB_PROMPT_CANCEL_FAILED", cancelError)
                        }
                    }
                    true
                }
            }
            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_INSTALLED revision=4 scheme=quark realStack=true")
        } catch (error: Throwable) {
            handles.asReversed().forEach { handle ->
                try { handle.unhook() } catch (_: Exception) { /* Release every installed hook. */ }
            }
            handles.clear()
            throw error
        }
    }

    private fun managerPrompt(client: Any?, web: Any?, source: String, message: String): String {
        if (web == null) return BrowserInternalPromptPolicy.REJECTED
        sessions.values.firstNotNullOfOrNull { it.prompt(web, source, message) }?.let { return it }
        val currentUrl = targets.url(web)
        val decision = BrowserInternalPromptPolicy.fallback(source, currentUrl, message)
        module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_PROMPT_FALLBACK result=${decision.result} source=${BrowserInternalDocumentPolicy.kind(source)} current=${BrowserInternalDocumentPolicy.kind(currentUrl)}")
        return when (decision.result) {
            BrowserInternalPromptPolicy.Result.RECOVER -> {
                val route = checkNotNull(decision.route)
                val window = findWindow(client, web) ?: return BrowserInternalPromptPolicy.REJECTED
                if (!pendingRecovery.containsKey(window)) {
                    pendingRecovery[window] = route
                    val posted = window.post {
                        if (pendingRecovery[window] != route) return@post
                        pendingRecovery.remove(window)
                        // Navigation may have completed after the synchronous prompt returned.
                        try {
                            if (targets.web(window) !== web || BrowserInternalRoute.parse(targets.url(web)) != route) return@post
                            sessions[window]?.restore(route) ?: load(window, route)
                            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_RECOVERED reason=stale_handshake")
                        } catch (error: Exception) {
                            module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_TAB_RECOVERY_FAILED", error)
                        }
                    }
                    if (!posted) pendingRecovery.remove(window)
                }
                BrowserInternalPromptPolicy.RETRY
            }
            BrowserInternalPromptPolicy.Result.WAIT_FOR_URL -> BrowserInternalPromptPolicy.RETRY
            BrowserInternalPromptPolicy.Result.PASS, BrowserInternalPromptPolicy.Result.REJECT -> BrowserInternalPromptPolicy.REJECTED
        }
    }

    private var loading = false
    private fun load(window: View, route: BrowserInternalRoute) {
        if (loading) return
        val activity = activity(window.context) ?: return
        val session = sessions.getOrPut(window) {
            val owner = WeakReference(window)
            ExtensionManagerHost(window, targets, activity, module, repository, importer, document) { next ->
                val controller = owner.get()?.let(targets::controller) ?: error("夸克标签控制器尚未就绪")
                openWithController(controller, next)
            }
        }
        loading = true
        try { session.load(route) } catch (error: Exception) {
            release(window)
            module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_TAB_LOAD_FAILED", error)
            throw error
        } finally { loading = false }
    }

    fun open(window: View, route: BrowserInternalRoute) {
        if (opening) return
        sessions.values.firstOrNull { it.visible() }?.let { it.select(route); return }
        val owner = targets.controller(window) ?: controllers.asReversed().firstNotNullOfOrNull { it.get() }
        ?: error("夸克标签控制器尚未就绪，请重新打开网页后重试")
        openWithController(owner, route)
    }
    fun create(url: String, active: Boolean): View {
        val owner = controllers.asReversed().firstNotNullOfOrNull { it.get() }
            ?: error("Browser tab controller unavailable")
        return create(owner, url, active)
    }
    private fun create(owner: Any, url: String, active: Boolean): View {
        check(!opening) { "Browser is already opening a tab" }
        val params = targets.parameters.getConstructor().newInstance()
        targets.parameterUrl.set(params, url)
        opening = true
        val window = try { checkNotNull(targets.createTab.invoke(owner, url, true, true, false, active, false, params) as? View) { "Host refused new tab" } }
        finally { opening = false }
        BrowserInternalRoute.parse(url)?.let { load(window, it) }
        return window
    }
    fun navigate(window: View, url: String) {
        val route = BrowserInternalRoute.parse(url)
        if (route != null) load(window, route)
        else targets.windowLoad.invoke(window, url, false, "")
    }
    fun remove(window: View) {
        val owner = targets.controller(window) ?: error("Browser controller unavailable")
        val manager = checkNotNull(targets.windowManager.invoke(owner))
        val stacks = checkNotNull(targets.stackManager.invoke(owner))
        var index = targets.stackIndex.invoke(manager, window) as Int
        check(index >= 0) { "Window is not a root browser tab" }
        val before = targets.stackCount.invoke(stacks) as Int
        // The host's detachWindow only removes an entry inside a stack. A root
        // tab must use the stack manager, which selects a remaining tab and
        // dispatches onRemoveWindowStack to the host controllers.
        if (before <= 1) {
            val home = create(owner, "ext:lp:home", active = true)
            check(home !== window && (targets.stackCount.invoke(stacks) as Int) > 1) { "Host could not create a replacement tab" }
            index = targets.stackIndex.invoke(manager, window) as Int
            check(index >= 0) { "Tab changed while preparing its replacement" }
        }
        check(targets.closeStack.invoke(stacks, index) == true) { "Host refused to close tab" }
        check((targets.stackIndex.invoke(manager, window) as Int) < 0) { "Host has not removed tab" }
        release(window, clearRecovery = true)
        module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_CLOSED revision=1 mechanism=host_stack remaining=${targets.stackCount.invoke(stacks)}")
    }

    private fun openWithController(owner: Any, route: BrowserInternalRoute) {
        if (opening) return
        opening = true
        try {
            val params = targets.parameters.getConstructor().newInstance()
            targets.parameterUrl.set(params, route.url)
            // String, restrict count, show limit tip, reuse-on-rejection, foreground, prerender, parameters.
            targets.createTab.invoke(owner, route.url, true, true, false, true, false, params)
            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TAB_OPEN revision=2 newStack=true")
        } finally { opening = false }
    }

    private fun remember(value: Any) {
        controllers.removeAll { it.get() == null }
        if (controllers.none { it.get() === value }) controllers += WeakReference(value)
    }
    private fun findWindow(client: Any?, web: Any): View? {
        sessions.keys.firstOrNull { targets.web(it) === web }?.let { return it }
        if (client == null) return null
        return generateSequence<Class<*>>(client.javaClass) { it.superclass }.take(8)
            .flatMap { it.declaredFields.asSequence() }.firstNotNullOfOrNull { field ->
                runCatching { field.isAccessible = true; field.get(client)?.takeIf(targets.window::isInstance) as? View }.getOrNull()
            }
    }
    private fun release(window: View, clearRecovery: Boolean = false) {
        pendingRecovery.remove(window)
        val session = sessions.remove(window) ?: return
        session.close()
        if (clearRecovery) {
            targets.recoveryUrl.invoke(window, "")
            targets.recoveryTitle.invoke(window, "")
        }
    }
    private fun releaseWeb(web: Any) {
        val keys = sessions.entries.filter { it.value.owns(web) }.map { it.key }
        keys.forEach { release(it, clearRecovery = true) }
    }
    private fun activity(context: Context): Activity? {
        var current = context
        repeat(16) {
            if (current is Activity) return current
            val next = (current as? ContextWrapper)?.baseContext ?: return null
            if (current === next) return null
            current = next
        }
        return null
    }
    private fun hook(method: Executable, action: (XposedInterface.Chain) -> Any?) {
        handles += module.hook(method).setId("purequark.browser.internal." + handles.size)
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain -> action(chain) }
    }
}
