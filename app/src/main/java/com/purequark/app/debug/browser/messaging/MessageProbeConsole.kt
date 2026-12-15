package com.purequark.app.debug.browser.messaging

import android.webkit.ConsoleMessage
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/** Hook a fresh base client attached only to this owned diagnostic WebView. */
internal object MessageProbeConsole {
    fun install(module: ModuleMain, webView: Any, receive: (ConsoleMessage) -> Boolean): () -> Unit {
        val sdk: Class<*> = webView.javaClass.classLoader!!.loadClass("com.uc.webview.export.WebView")
        val type: Class<*> = sdk.classLoader!!.loadClass("com.uc.webview.export.WebChromeClient")
        val method = type.declaredMethods.singleOrNull {
            it.name == "onConsoleMessage" && it.returnType == Boolean::class.javaPrimitiveType &&
                it.parameterTypes.contentEquals(arrayOf(ConsoleMessage::class.java))
        } ?: error("UC console callback is missing or ambiguous")
        val client: Any = type.getConstructor().newInstance()
        val setter: Method = sdk.getMethod("setWebChromeClient", type)
        val handle = module.hook(method).setId("purequark.debug.browser.message_console")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val message = chain.getArg(0) as? ConsoleMessage
                if (chain.thisObject === client && message != null && receive(message)) true else chain.proceed()
            }
        try { setter.invoke(webView, client) } catch (error: Throwable) { handle.unhook(); throw error }
        var closed = false
        return {
            if (!closed) {
                closed = true
                try { setter.invoke(webView, null) } finally { handle.unhook() }
            }
        }
    }
}
