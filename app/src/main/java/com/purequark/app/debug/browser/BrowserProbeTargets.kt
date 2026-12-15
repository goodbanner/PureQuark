package com.purequark.app.debug.browser

import android.app.Activity
import android.view.View
import android.webkit.ValueCallback
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeOwnershipProbe
import java.lang.reflect.Method
import java.lang.reflect.Proxy

/** Resolve UC SDK contracts and the actual implementation object; no version/offset table. */
internal class BrowserProbeTargets(activity: Activity) {
    private val sdk = activity.classLoader.loadClass("com.uc.webview.export.WebView")
    val webView: Any = sdk.getConstructor(android.content.Context::class.java).newInstance(activity)
    val view: View = webView as View
    private val extension: Any = checkNotNull(sdk.getMethod("getUCExtension").invoke(webView))
    private val implementation: Any by lazy {
        val fields = generateSequence(extension.javaClass) { it.superclass }.take(8)
            .flatMap { it.declaredFields.asSequence() }
            .filter { it.type.name == "com.uc.webview.internal.interfaces.IWebViewExtension" }.toList()
        val field = fields.singleOrNull() ?: error("UC extension implementation is missing or ambiguous")
        field.isAccessible = true
        checkNotNull(field.get(extension))
    }
    private val callback = ValueCallback::class.java
    private var provider: Any? = null
    private var capturedContents: Any? = null

    init {
        try {
            val settings = checkNotNull(sdk.getMethod("getSettings").invoke(webView))
            settings.javaClass.getMethod("setJavaScriptEnabled", Boolean::class.javaPrimitiveType)
                .invoke(settings, true)
            settings.javaClass.getMethod("setDomStorageEnabled", Boolean::class.javaPrimitiveType)
                .invoke(settings, false)
        } catch (error: Throwable) {
            cleanup { sdk.getMethod("destroy").invoke(webView) }
            throw error
        }
    }

    fun versions(): String {
        val instance = sdk.classLoader!!.loadClass($$"com.uc.webview.export.extension.ICoreVersion$Instance")
        val version = instance.getMethod("get").invoke(null) ?: return "core=unavailable"
        fun read(name: String): String = runCatching {
            version.javaClass.getMethod(name).invoke(version)?.toString()
                ?.replace(Regex("[^A-Za-z0-9._-]"), "_")?.take(64) ?: "unavailable"
        }.getOrDefault("unavailable")
        return "core=${read("version")} chrome=${read("chromeVersion")} features=${read("getCoreFeature")}"
    }

    fun capability(): String {
        val methods = implementation.javaClass.methods
        val isolate = methods.any { it.name == "evaluateJavascriptInIsolateContext" &&
                it.parameterTypes.contentEquals(arrayOf(String::class.java, callback)) }
        val all = extension.javaClass.methods.any { it.name == "evaluateJavascriptInAllFrame" }
        val register = runCatching {
            val core = sdk.classLoader!!.loadClass("com.uc.webview.export.extension.Sdk2CoreHost")
                .getMethod("impl").invoke(null)
            (core?.javaClass?.methods?.any { it.name == "updateUserScript" } == true).toString()
        }.getOrDefault("unknown")
        return "isolate=$isolate allFrame=$all userScriptApi=$register registration=not_tested"
    }

    fun bindBridge(bridge: BrowserProbeBridge): String =
        BrowserProbeBridgeHook.register(implementation, bridge, BrowserProbeBridgeHook.REPORT_NAME, { capturedContents = it }) {
            sdk.getMethod("addJavascriptInterface", Any::class.java, String::class.java)
                .invoke(webView, bridge, BrowserProbeBridgeHook.REPORT_NAME)
        }

    fun addDiagnosticBridge(bridge: Any, name: String) {
        BrowserProbeBridgeHook.register(implementation, bridge, name) {
            sdk.getMethod("addJavascriptInterface", Any::class.java, String::class.java).invoke(webView, bridge, name)
        }
    }
    fun removeDiagnosticBridge(name: String) {
        sdk.getMethod("removeJavascriptInterface", String::class.java).invoke(webView, name)
    }

    fun diagnosticOwnership(): NativeOwnershipProbe =
        NativeOwnershipProbe(checkNotNull(capturedContents) { "Bind the diagnostic bridge first" }, implementation)

    fun bindHead(token: String, report: (Int, Boolean) -> Unit) {
        val type = sdk.classLoader!!.loadClass($$"com.uc.webview.export.extension.UCExtension$InjectJSProvider")
        val nodes = type.getField("TYPE_HEAD_START_NODES").getInt(null)
        check(nodes == 16) { "Unverified UC provider contract" }
        provider = Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { proxy, method, arguments ->
            when (method.name) {
                "getJS" -> {
                    val kind = arguments?.getOrNull(0) as? Int ?: -1
                    val url = arguments?.getOrNull(1) as? String
                    val allowed = BrowserProbeReport.isFixtureUrl(url, token)
                    report(kind, allowed)
                    if (allowed && kind == nodes) "<script>${BrowserProbeScripts.head(token)}</script>" else ""
                }
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> proxy === arguments?.getOrNull(0)
                "toString" -> "PureQuarkProbeProvider"
                else -> null
            }
        }
        extension.javaClass.getMethod("setInjectJSProvider", type, Int::class.javaPrimitiveType)
            .invoke(extension, provider, nodes)
    }

    fun load(url: String) { sdk.getMethod("loadUrl", String::class.java).invoke(webView, url) }

    fun evaluate(mode: String, script: String, result: (String?) -> Unit) {
        val target = if (mode == "isolate") implementation else if (mode == "all") extension else webView
        val name = when (mode) {
            "isolate" -> "evaluateJavascriptInIsolateContext"
            "all" -> "evaluateJavascriptInAllFrame"
            else -> "evaluateJavascript"
        }
        val method: Method = target.javaClass.getMethod(name, String::class.java, callback)
        method.isAccessible = true
        method.invoke(target, script, ValueCallback<String?> { result(it) })
    }

    fun close(observe: ((String, Boolean, String) -> Unit)? = null) {
        fun step(name: String, action: () -> Unit) {
            try { action(); observe?.invoke(name, true, "none") }
            catch (error: Exception) { observe?.invoke(name, false, (error.cause ?: error).javaClass.simpleName) }
        }
        step("stop_loading") { sdk.getMethod("stopLoading").invoke(webView) }
        step("remove_bridge") { sdk.getMethod("removeJavascriptInterface", String::class.java).invoke(webView, BrowserProbeBridgeHook.REPORT_NAME) }
        step("remove_provider") {
            val type = sdk.classLoader!!.loadClass($$"com.uc.webview.export.extension.UCExtension$InjectJSProvider")
            extension.javaClass.getMethod("setInjectJSProvider", type, Int::class.javaPrimitiveType)
                .invoke(extension, null, 16)
        }
        provider = null
        capturedContents = null
        step("sdk_destroy") { sdk.getMethod("destroy").invoke(webView) }
    }

    private fun cleanup(action: () -> Unit) {
        try { action() } catch (_: Exception) { /* Continue releasing this owned WebView. */ }
    }

}
