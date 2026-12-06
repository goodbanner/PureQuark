package com.purequark.app.feature.popup

import android.util.Log
import android.webkit.ConsoleMessage
import androidx.core.net.toUri
import com.purequark.app.config.ModuleSettings

/**
 * Reuse UC's head-start HTML provider, already used by WebViewWrapper and Compass.
 * TYPE_HEAD_START_NODES=16 and getJS(int, String) were verified in this APK.
 * Preserve the provider and its complete original HTML; no extra network requests,
 * page reload, response rewriting or replacement of the normal payment controls.
 */
internal class PopupWebHook(
    private val hooks: PopupHookGroup,
    private val loader: ClassLoader,
    private val settings: ModuleSettings.Snapshot,
) {
    private val html = "<script>${PopupWebScript.create(settings)}</script>"

    fun install() {
        val extension = Class.forName("com.uc.webview.export.extension.UCExtension", false, loader)
        val provider = Class.forName(
            $$"com.uc.webview.export.extension.UCExtension$InjectJSProvider", false, loader,
        )
        val nodes = provider.getField("TYPE_HEAD_START_NODES").getInt(null)
        check(nodes == 16)
        hooks.hook(extension.getDeclaredMethod(
            "setInjectJSProvider", provider, Int::class.javaPrimitiveType!!,
        )) { chain ->
            try {
                val instance = chain.getArg(0)
                val mask = chain.getArg(1) as Int
                if (instance != null && mask and nodes != 0) bind(instance.javaClass, nodes)
            } catch (error: Exception) {
                hooks.report("POPUP_WEB_BIND_FAILED type=${error.javaClass.simpleName}", Log.WARN)
            }
            chain.proceed()
        }
        if (settings.popupDiagnostics) {
            try {
                installConsoleRelay()
            } catch (error: Exception) {
                hooks.report("POPUP_WEB_CONSOLE_FAILED type=${error.javaClass.simpleName}", Log.WARN)
            }
        }
    }

    private fun installConsoleRelay() {
        val view = Class.forName("com.uc.webview.export.WebView", false, loader)
        val client = Class.forName("com.uc.webview.export.WebChromeClient", false, loader)
        val messageType = ConsoleMessage::class.java
        val safeMessage = Regex("\\[PureQuark] (POPUP_WEB_[A-Z_]+(?: [A-Za-z0-9_=]+)*)")
        hooks.hook(view.getDeclaredMethod("setWebChromeClient", client)) { chain ->
            try {
                val receiver = chain.getArg(0)
                if (receiver != null) {
                    hooks.hook(receiver.javaClass.getMethod("onConsoleMessage", messageType)) { call ->
                        try {
                            val text = (call.getArg(0) as? ConsoleMessage)?.message()
                            val match = text?.takeIf { it.length <= 180 }?.let(safeMessage::matchEntire)
                            if (match != null) hooks.report(match.groupValues[1])
                        } catch (_: Exception) {
                            // Forward every console event to the host exactly once.
                        }
                        call.proceed()
                    }
                }
            } catch (error: Exception) {
                hooks.report("POPUP_WEB_CONSOLE_FAILED type=${error.javaClass.simpleName}", Log.WARN)
            }
            chain.proceed()
        }
    }

    private fun bind(type: Class<*>, nodes: Int) {
        val getJs = type.getMethod("getJS", Int::class.javaPrimitiveType!!, String::class.java)
        check(getJs.returnType == String::class.java)
        hooks.hook(getJs) { chain ->
            val original = chain.proceed()
            try {
                if (chain.getArg(0) != nodes || !isMemberPage(chain.getArg(1) as? String)) {
                    original
                } else {
                    val existing = original as? String ?: ""
                    if (existing.contains(PopupWebScript.MARKER)) original else {
                        if (settings.popupDiagnostics) hooks.report("POPUP_WEB_INJECTED stage=head")
                        html + existing
                    }
                }
            } catch (error: Exception) {
                hooks.report("POPUP_WEB_INJECT_FAILED type=${error.javaClass.simpleName}", Log.WARN)
                original
            }
        }
    }

    private fun isMemberPage(value: String?): Boolean {
        if (value == null || value.length > 8192) return false
        val uri = value.toUri()
        return uri.scheme == "https" && uri.host == "b.quark.cn" &&
                uri.userInfo == null && uri.port in setOf(-1, 443) &&
                uri.encodedPath == "/apps/quark_cloudcheckoutsvipplus/routes/qkvipfull"
    }
}
