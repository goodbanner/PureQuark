package com.purequark.app.feature.browser.runtime

import android.util.Log
import android.view.View
import com.purequark.app.feature.browser.internal.BrowserInternalRoute
import com.purequark.app.feature.browser.internal.BrowserInternalTargets
import com.purequark.app.feature.browser.store.BrowserStoreHost
import com.purequark.app.feature.extension.runtime.page.ExtensionPageAddress
import com.purequark.app.feature.extension.runtime.tabs.ExtensionTabRegistry
import com.purequark.app.feature.extension.runtime.session.ExtensionProcessSessions
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.lang.ref.WeakReference
import java.net.URI
import java.util.WeakHashMap

/** Real host windows only. Dedicated diagnostic/background WebViews are never admitted. */
internal class BrowserTabLifecycleHook(
    private val module: ModuleMain,
    private val targets: BrowserInternalTargets,
    private val tabs: ExtensionTabRegistry,
    private val store: BrowserStoreHost? = null,
    private val internalUrl: (View) -> String? = { null },
) {
    private data class Binding(val id: Int, var web: WeakReference<Any>)
    private val windows = WeakHashMap<View, Binding>()
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val privateMode = targets.sdk.getMethod("isPrivateBrowsingEnabled")
    private val title = targets.sdk.getMethod("getTitle")
    private val current = targets.window.getMethod("isCurrentWindow")
    private val destroyed = targets.window.getMethod("isDestroyed")
    private var redirecting = false
    private var requestSerial = 0L
    private val requests = WeakHashMap<Any, Pair<String, String>>()
    fun tab(window: View): Int? = windows[window]?.id
    /** A host window exists before its U4 WebView has finished attaching. Publish the accepted navigation now. */
    fun publish(window: View, url: String, active: Boolean): Int {
        val web = targets.web(window)
        val binding = windows.getOrPut(window) { Binding(tabs.create(), WeakReference(web)) }
        val owner = URI(url).host?.takeIf { ExtensionPageAddress.fromUrl(it, url) != null }
        tabs.own(binding.id, owner)
        tabs.update(binding.id, url, "", active, privateMode = web?.let { privateMode.invoke(it) != false } == true)
        return binding.id
    }
    fun window(id: Int): View? = windows.entries.firstOrNull { it.value.id == id }?.key
    fun normalWindowAvailable(): Boolean = windows.keys.any { window ->
        current.invoke(window) == true && targets.web(window)?.let { privateMode.invoke(it) == false } == true
    }
    private fun details(web: Any, url: String, method: String = "GET"): org.json.JSONObject? {
        val binding = binding(web) ?: return null
        if (privateMode.invoke(web) != false || runCatching { URI(url).scheme }.getOrNull() !in setOf("http", "https")) return null
        return org.json.JSONObject().put("tabId", binding.id).put("frameId", 0).put("parentFrameId", -1)
            .put("url", url).put("method", method).put("type", "main_frame").put("timeStamp", System.currentTimeMillis())
    }
    private fun redirect(web: Any, url: String, method: String): Boolean {
        if (redirecting) return false
        val data = details(web, url, method) ?: return false
        if (requests[web]?.first != url) {
            val id = "navigation-${++requestSerial}"
            requests[web] = url to id
            tabs.navigation("webRequest.onBeforeRequest", org.json.JSONObject(data.toString()).put("requestId", id))
            tabs.navigation("webNavigation.onBeforeNavigate", org.json.JSONObject(data.toString()))
        }
        val target = ExtensionProcessSessions.navigation(url, data.getInt("tabId"), method) ?: return false
        module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_NAVIGATION_RULE tab=${data.getInt("tabId")} action=${if (target.isEmpty()) "block" else "redirect"} scope=main_frame")
        if (target.isNotEmpty() && target != url) {
            redirecting = true
            try { targets.sdk.getMethod("loadUrl", String::class.java).invoke(web, target) }
            finally { redirecting = false }
        }
        requests.remove(web)
        return target != url
    }

    fun install() {
        try {
            for (method in targets.client.declaredMethods.filter { it.name == "shouldOverrideUrlLoading" && it.parameterCount == 2 }) {
                handles += module.hook(method).setId("purequark.extension.navigation.${handles.size}")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        val web = chain.getArg(0)
                        val request = chain.getArg(1)
                        val url = (request as? String) ?: request?.let { method.parameterTypes[1].getMethod("getUrl").invoke(it)?.toString() }
                        val main = request is String || request?.let { method.parameterTypes[1].getMethod("isForMainFrame").invoke(it) } == true
                        val verb = if (request is String) "GET" else request?.let { method.parameterTypes[1].getMethod("getMethod").invoke(it) as? String } ?: "GET"
                        if (web != null && url != null && main && !url.startsWith("javascript:", true)) {
                            store?.beforeNavigation(web, url, chain.thisObject)
                            store?.invalidate(web)
                        }
                        if (web != null && url != null && main && redirect(web, url, verb)) true else chain.proceed()
                    }
            }
            targets.sdk.declaredMethods.filter { it.name == "loadUrl" && it.parameterCount > 0 && it.parameterTypes[0] == String::class.java }.forEach { method ->
                handles += module.hook(method).setId("purequark.extension.navigation.load.${handles.size}")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                        val web = chain.thisObject; val url = chain.getArg(0) as? String
                        if (web != null && url != null) store?.beforeNavigation(web, url)
                        if (web != null && url != null && redirect(web, url, "GET")) null else chain.proceed()
                    }
            }
            for (method in targets.sdk.declaredMethods.filter { it.name in setOf("loadUrl", "loadData", "loadDataWithBaseURL", "reload", "goBack", "goForward", "goBackOrForward") }) {
                before(method) { web, args ->
                    val url = args.firstOrNull() as? String
                    if (method.name != "loadUrl" || url?.startsWith("javascript:", true) != true) {
                        if (web != null) when (method.name) {
                            "reload" -> store?.beforeNavigation(web, targets.url(web))
                            "goBack" -> store?.beforeHistoryNavigation(web, -1)
                            "goForward" -> store?.beforeHistoryNavigation(web, 1)
                            "goBackOrForward" -> store?.beforeHistoryNavigation(web, (args.firstOrNull() as? Int) ?: 0)
                            "loadData", "loadDataWithBaseURL" -> store?.restoreUserAgent(web)
                        }
                        web?.let { store?.invalidate(it) }
                        binding(web)?.let { ExtensionProcessSessions.invalidate(checkNotNull(web)); tabs.invalidate(it.id, "navigation_requested") }
                    }
                }
            }
            targets.client.methods.single { it.name == "onPageStarted" && it.parameterCount == 3 }.let { method ->
                before(method) { client, args ->
                    val web = args.getOrNull(0) ?: return@before
                    store?.pageStarted(web, args.getOrNull(1) as? String ?: "", client)
                    store?.invalidate(web)
                    binding(web)?.let { ExtensionProcessSessions.invalidate(web); tabs.invalidate(it.id, "page_started"); refresh(web) }
                }
            }
            targets.client.methods.single { it.name == "onPageFinished" && it.parameterCount == 2 }.let { method ->
                before(method) { _, args ->
                    val web = args.getOrNull(0) ?: return@before
                    refresh(web)
                    binding(web)?.let { tabs.finished(it.id, args.getOrNull(1) as? String ?: "") }
                    details(web, args.getOrNull(1) as? String ?: "")?.let { tabs.navigation("webNavigation.onCompleted", it) }
                    requests.remove(web)?.let { (url, id) -> details(web, url)?.let { tabs.navigation("webRequest.onCompleted", it.put("requestId", id)) } }
                }
            }
            targets.client.methods.single { it.name == "doUpdateVisitedHistory" && it.parameterCount == 3 }.let { method ->
                before(method) { _, args -> args.getOrNull(0)?.let(::refresh) }
            }
            for (method in targets.client.declaredMethods.filter { it.name == "onReceivedError" && it.parameterCount == 3 }) {
                before(method) { _, args ->
                    val web = args.getOrNull(0) ?: return@before
                    val request = args.getOrNull(1) ?: return@before
                    val type = method.parameterTypes[1]
                    if (type.getMethod("isForMainFrame").invoke(request) != true) return@before
                    val url = type.getMethod("getUrl").invoke(request)?.toString() ?: return@before
                    details(web, url)?.let { data ->
                        data.put("error", "net::ERR_FAILED")
                        tabs.navigation("webNavigation.onErrorOccurred", data)
                        requests.remove(web)?.let { (_, id) -> tabs.navigation("webRequest.onErrorOccurred", org.json.JSONObject(data.toString()).put("requestId", id)) }
                    }
                }
            }
            targets.sdk.getMethod("destroy").let { method ->
                before(method) { web, _ ->
                    web?.let { store?.destroyWeb(it) }
                    windows.entries.firstOrNull { it.value.web.get() === web }?.key?.let(::destroy)
                }
            }
            val privacy = targets.window.getMethod("onIncognitoModeChanged", Boolean::class.javaPrimitiveType)
            handles += module.hook(privacy).setId("purequark.extension.tabs.privacy")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val window = chain.thisObject as? View
                    window?.let { targets.web(it) }?.let { store?.restoreUserAgent(it); store?.invalidate(it) }
                    window?.let { windows[it] }?.let { binding ->
                        binding.web.get()?.let(ExtensionProcessSessions::invalidate)
                        tabs.invalidate(binding.id, "privacy_changed")
                        tabs.update(binding.id, "", "", active = false, privateMode = true)
                    }
                    val result = chain.proceed()
                    if (window != null) observe(window)
                    result
                }
            module.record(Log.INFO, ModuleMain.TAG, "EXTENSION_TABS_INSTALLED revision=2 scope=top_frame nativeFrameBinding=false navigation=session_rules request=nonblocking")
        } catch (error: Exception) {
            handles.asReversed().forEach { handle -> try { handle.unhook() } catch (_: Exception) { /* Roll back. */ } }
            handles.clear(); throw error
        }
    }
    fun observe(window: View) {
        if (destroyed.invoke(window) != false) { destroy(window); return }
        val binding = windows.getOrPut(window) { Binding(tabs.create(), WeakReference(targets.web(window))) }
        val web = targets.web(window) ?: return
        if (binding.web.get() !== web) {
            binding.web.get()?.let { store?.restoreUserAgent(it) }
            binding.web.get()?.let { store?.invalidate(it) }
            binding.web.get()?.let(ExtensionProcessSessions::invalidate)
            tabs.invalidate(binding.id, "webview_replaced"); binding.web = WeakReference(web)
        }
        val private = privateMode.invoke(web) != false
        val route = BrowserInternalRoute.parse(internalUrl(window) ?: targets.windowUrl.invoke(window) as? String)
        val address = route?.takeIf { it.view == "page" }?.let { "chrome-extension://${it.id}/${it.page}" }
        tabs.own(binding.id, if (address != null) route.id else null)
        tabs.update(binding.id, address ?: targets.url(web), title.invoke(web) as? String ?: "", current.invoke(window) == true, private)
        ExtensionProcessSessions.observe(web, binding.id)
        store?.observe(window, web)
    }
    fun destroy(window: View) { store?.destroy(window); windows.remove(window)?.let { binding -> binding.web.get()?.let { requests.remove(it); ExtensionProcessSessions.invalidate(it) }; tabs.remove(binding.id) } }
    private fun binding(web: Any?): Binding? = windows.values.firstOrNull { it.web.get() === web }
    private fun refresh(web: Any) { windows.entries.firstOrNull { it.value.web.get() === web }?.key?.let(::observe) }
    private fun before(method: Method, action: (Any?, Array<Any?>) -> Unit) {
        handles += module.hook(method).setId("purequark.extension.tabs.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                try { action(chain.thisObject, Array(method.parameterCount) { chain.getArg(it) }) }
                catch (error: Exception) { module.record(Log.WARN, ModuleMain.TAG, "EXTENSION_TAB_OBSERVER_FAILED", error) }
                chain.proceed()
            }
    }
}
