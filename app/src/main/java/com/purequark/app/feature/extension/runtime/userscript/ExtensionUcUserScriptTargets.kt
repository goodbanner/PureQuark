package com.purequark.app.feature.extension.runtime.userscript

import android.webkit.ValueCallback
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Previously verified UC SDK contracts; no offsets, private-name guesses or page JS interface. */
internal class ExtensionUcUserScriptTargets(loader: ClassLoader) {
    private val sdk: Class<*> = loader.loadClass("com.uc.webview.export.WebView")
    private val core: Any = checkNotNull(loader.loadClass("com.uc.webview.export.extension.Sdk2CoreHost").getMethod("impl").invoke(null))
    private val update = resolve("updateUserScript", String::class.java, HashMap::class.java)
    private val remove = resolve("removeUserScript", String::class.java)
    private val extension = sdk.getMethod("getUCExtension")
    private val url = sdk.getMethod("getUrl")
    private val privateMode = sdk.getMethod("isPrivateBrowsingEnabled")
    fun url(web: Any): String = url.invoke(web) as? String ?: ""
    fun privateMode(web: Any): Boolean = privateMode.invoke(web) != false
    fun register(id: String, source: String, origins: List<String>) {
        // UC mutates script to byte[]; a fresh map is required for every update.
        update.invoke(core, id, hashMapOf<String, Any>("script" to source, "white_list" to ArrayList(origins),
            "black_list" to arrayListOf<String>(), "timing" to "t0", "frames" to "1", "isolate_js_context" to "1"))
    }
    fun remove(id: String) { remove.invoke(core, id) }
    fun evaluate(web: Any, source: String, result: (String?) -> Unit) {
        val wrapper = checkNotNull(extension.invoke(web))
        val field = generateSequence<Class<*>>(wrapper.javaClass) { it.superclass }.take(8)
            .flatMap { it.declaredFields.asSequence() }.single {
                !Modifier.isStatic(it.modifiers) && it.type.name == "com.uc.webview.internal.interfaces.IWebViewExtension"
            }.apply { isAccessible = true }
        val impl = checkNotNull(field.get(wrapper))
        impl.javaClass.getMethod("evaluateJavascriptInIsolateContext", String::class.java, ValueCallback::class.java)
            .apply { isAccessible = true }.invoke(impl, source, ValueCallback<String?> { result(it) })
    }
    private fun resolve(name: String, vararg parameters: Class<*>): Method = core.javaClass.methods.single {
        it.name == name && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(parameters)
    }.apply { isAccessible = true }
}
