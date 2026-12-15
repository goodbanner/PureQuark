package com.purequark.app.feature.browser.runtime

import android.content.Context
import android.os.Looper
import android.webkit.ValueCallback

/** Process-owned UC WebView, never attached to a tab and never given an Activity context. */
internal class ExtensionBackgroundView(context: Context, loader: ClassLoader, url: String) : AutoCloseable {
    private val type = loader.loadClass("com.uc.webview.export.WebView")
    private val view: Any
    init {
        check(Looper.myLooper() == Looper.getMainLooper())
        val app = context.applicationContext ?: context
        view = type.getConstructor(Context::class.java).newInstance(app)
        try {
            val settings = checkNotNull(type.getMethod("getSettings").invoke(view))
            settings.javaClass.getMethod("setJavaScriptEnabled", Boolean::class.javaPrimitiveType).invoke(settings, true)
            settings.javaClass.getMethod("setDomStorageEnabled", Boolean::class.javaPrimitiveType).invoke(settings, false)
            type.getMethod("onResume").invoke(view)
            type.getMethod("loadUrl", String::class.java).invoke(view, url)
        } catch (error: Exception) { type.getMethod("destroy").invoke(view); throw error }
    }
    override fun close() {
        try {
            type.getMethod("evaluateJavascript", String::class.java, ValueCallback::class.java)
                .invoke(view, "window.pqCloseBackground&&window.pqCloseBackground()", null)
        } finally {
            try { type.getMethod("stopLoading").invoke(view) }
            finally { type.getMethod("destroy").invoke(view) }
        }
    }
}
