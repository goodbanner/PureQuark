package com.purequark.app.feature.browser.internal

import android.view.View
import android.webkit.ValueCallback
import com.purequark.app.compat.DexLocator
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Java contracts are validated before any hook is installed; obfuscated members use DexKit. */
internal class BrowserInternalTargets private constructor(
    val window: Class<*>,
    val controller: Class<*>,
    val parameters: Class<*>,
    val createTab: Method,
    val routeLoad: Method,
    val parameterUrl: Field,
    val windowLoad: Method,
    val loadDocument: Method,
    val sdk: Class<*>,
    val client: Class<*>,
    val chrome: Class<*>,
    val searchSubmission: Method,
    val searchText: Field,
    val stackCount: Method,
) {
    private val loading = ThreadLocal<Boolean>()
    val loadingDocument: Boolean get() = loading.get() == true
    val wrapper: Method = window.getMethod("getWebView")
    val browser: Method = wrapper.returnType.getMethod("getBrowserWebView")
    val getUrl: Method = sdk.getMethod("getUrl")
    val evaluate: Method = sdk.getMethod("evaluateJavascript", String::class.java, ValueCallback::class.java)
    val recoveryUrl: Method = window.getMethod("setCustomRecoveryUrl", String::class.java)
    val recoveryTitle: Method = window.getMethod("setCustomRecoveryTitle", String::class.java)
    val windowUrl: Method = window.getMethod("getUrl")
    val windowManager: Method = inherited(controller, "getWindowManager")
    val stackManager: Method = inherited(controller, "getWindowStackManager")
    val stackIndex: Method = windowManager.returnType.methods.single {
        it.returnType == Int::class.javaPrimitiveType && it.parameterCount == 1 &&
                it.parameterTypes[0].name == "com.ucpro.ui.base.environment.windowmanager.AbsWindow"
    }
    val closeStack: Method = stackManager.returnType.methods.single {
        it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.toList() == listOf(Int::class.javaPrimitiveType)
    }

    fun web(window: View): Any? = wrapper.invoke(window)?.let { browser.invoke(it) }
    fun url(web: Any): String = getUrl.invoke(web) as? String ?: ""
    fun evaluate(web: Any, script: String, result: (String?) -> Unit = {}) {
        evaluate.invoke(web, script, ValueCallback<String?> { result(it) })
    }
    fun load(window: View, url: String, html: String) {
        loading.set(true)
        try { loadDocument.invoke(window, url, html, "text/html", "utf-8", url, false, null) }
        finally { loading.remove() }
    }
    fun controller(window: View): Any? =
        generateSequence<Class<*>>(window.javaClass) { it.superclass }.take(8)
            .flatMap { it.declaredFields.asSequence() }.filterNot { Modifier.isStatic(it.modifiers) }
            .firstNotNullOfOrNull { field ->
                runCatching { field.isAccessible = true; field.get(window)?.takeIf(controller::isInstance) }.getOrNull()
            }

    companion object {
        private fun inherited(type: Class<*>, name: String): Method =
            generateSequence(type) { it.superclass }.firstNotNullOfOrNull { owner ->
                runCatching { owner.getDeclaredMethod(name).apply { isAccessible = true } }.getOrNull()
            } ?: error("Host controller method unavailable: $name")

        fun resolve(dex: DexLocator, loader: ClassLoader): BrowserInternalTargets {
            val window = loader.loadClass("com.ucpro.feature.webwindow.WebWindow")
            val controller = loader.loadClass("com.ucpro.feature.webwindow.WebController")
            val create = controller.declaredMethods.single {
                it.name == "createWebWindowInNewStack" && it.returnType == window && it.parameterCount == 7 &&
                        it.parameterTypes.take(6) == listOf(String::class.java, Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType,
                    Boolean::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            }.apply { isAccessible = true }
            val parameters = create.parameterTypes.last()
            val route = controller.declaredMethods.single {
                it.name == "handleLoadUrlByParam" && it.parameterTypes.toList() == listOf(parameters) &&
                        it.returnType == Void.TYPE
            }.apply { isAccessible = true }
            val url = dex.resolveField("browser.internal.url.v1", {
                it.declaringClass == parameters && it.type == String::class.java && !Modifier.isStatic(it.modifiers)
            }) { bridges ->
                val getter = window.getMethod("getLoadUrl")
                bridges.asSequence().mapNotNull { it.getMethodData(getter) }
                    .flatMap { it.usingFields.asSequence() }.filter { it.usingType.isRead() }
                    .mapNotNull { runCatching { it.field.getFieldInstance(loader) }.getOrNull() }
                    .filter { it.declaringClass == parameters && it.type == String::class.java }.distinct().toList()
            }
            val load = dex.resolve("browser.internal.load.v1", {
                it.declaringClass == window && it.returnType == Void.TYPE &&
                        it.parameterTypes.toList() == listOf(String::class.java, Boolean::class.javaPrimitiveType, String::class.java)
            }) { bridges -> with(dex) { strings(bridges, "dont_load_url").mapNotNull { it.reflect() } } }
            val document = window.declaredMethods.single {
                it.returnType == Void.TYPE && it.parameterTypes.toList() ==
                        listOf(String::class.java, String::class.java, String::class.java, String::class.java,
                            String::class.java, Boolean::class.javaPrimitiveType, String::class.java)
            }.apply { isAccessible = true }
            val sdk = loader.loadClass("com.uc.webview.export.WebView")
            val client = loader.loadClass("com.ucpro.feature.webwindow.webview.WebViewClientImpl")
            val chromeBase = loader.loadClass("com.uc.webview.export.WebChromeClient")
            fun validChrome(type: Class<*>): Boolean = chromeBase.isAssignableFrom(type) &&
                    type.name.startsWith("com.ucpro.feature.webwindow.webview.") &&
                    type.declaredMethods.any { it.name == "onReceivedTitle" } &&
                    type.declaredMethods.any { it.name == "onJsPrompt" && it.parameterCount == 5 }
            val directChrome = runCatching { loader.loadClass("com.ucpro.feature.webwindow.webview.w") }
                .getOrNull()?.takeIf(::validChrome)
            val chrome = directChrome ?: dex.resolveClass("browser.internal.chrome.v1", ::validChrome) { bridges ->
                bridges.flatMap { bridge -> bridge.findMethod { matcher { name("onJsPrompt"); paramCount(5) } } }
                    .mapNotNull { data -> runCatching { data.getMethodInstance(loader).declaringClass }.getOrNull() }
            }
            val submission = dex.resolve("browser.internal.search.v1", {
                Modifier.isStatic(it.modifiers) && it.returnType == Boolean::class.javaPrimitiveType &&
                        it.parameterCount == 3 && it.parameterTypes[0] == parameters &&
                        it.parameterTypes[2] == Runnable::class.java
            }) { bridges -> with(dex) {
                strings(bridges, "param", "continuation", "native_search_engine_request", "searchText")
                    .mapNotNull { it.reflect() }
            } }
            val searchText = dex.resolveField("browser.internal.search_text.v1", {
                it.declaringClass == parameters && it.type == String::class.java && it != url
            }) { bridges ->
                bridges.asSequence().mapNotNull { it.getMethodData(submission) }
                    .flatMap { it.usingFields.asSequence() }.filter { it.usingType.isRead() }
                    .mapNotNull { runCatching { it.field.getFieldInstance(loader) }.getOrNull() }
                    .filter { it.declaringClass == parameters && it.type == String::class.java && it != url }
                    .distinct().toList()
            }
            check(View::class.java.isAssignableFrom(window))
            check(parameters.getConstructor().parameterCount == 0)
            val stacks = inherited(controller, "getWindowStackManager").returnType
            // The host records the stack count at the end of createWebWindowInNewStack.
            val count = dex.resolve("browser.internal.stack_count.v1", {
                it.declaringClass == stacks && it.returnType == Int::class.javaPrimitiveType && it.parameterCount == 0
            }) { bridges -> with(dex) {
                bridges.asSequence().mapNotNull { it.getMethodData(create) }.flatMap { it.invokes.asSequence() }
                    .mapNotNull { it.reflect() }.filter {
                        it.declaringClass == stacks && it.returnType == Int::class.javaPrimitiveType && it.parameterCount == 0
                    }.distinct().toList()
            } }
            return BrowserInternalTargets(window, controller, parameters, create, route, url, load, document,
                sdk, client, chrome, submission, searchText, count)
        }
    }
}
