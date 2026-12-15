package com.purequark.app.ui.extension

import android.app.Activity
import android.os.Handler
import android.os.Looper
import android.view.View
import android.webkit.ValueCallback
import android.view.KeyEvent
import android.widget.FrameLayout
import com.purequark.app.feature.extension.runtime.session.ExtensionProcessSessions
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme
import org.json.JSONObject

/** One original package document in an Activity-owned U4 view. Dismissal never stops its backend. */
internal class ExtensionActionPopup(activity: Activity, anchor: View,
    private val id: String, private val url: String, private val report: (Exception) -> Unit,
    private val dismissed: () -> Unit) : AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private val sdk = activity.classLoader.loadClass("com.uc.webview.export.WebView")
    private val web = sdk.getConstructor(android.content.Context::class.java).newInstance(activity)
    private val view = web as View
    private val density = activity.resources.displayMetrics.density
    private val frame = android.graphics.Rect().also(anchor::getWindowVisibleDisplayFrame)
    private val maximum = (frame.bottom - IntArray(2).also(anchor::getLocationOnScreen)[1] - anchor.height - Theme.dp(activity,24))
        .coerceAtLeast(Theme.dp(activity,48))
    private val content = FrameLayout(activity).apply {
        addView(view, FrameLayout.LayoutParams(-1, Theme.dp(activity, 72)))
    }
    private val surface = ExtensionPopupSurface(activity, content, anchor, 400, ExtensionPopupSurface.Kind.ACTION)
    private var closed = false
    private var pending = false
    private var lastHeight = 0
    private val poll = object : Runnable {
        override fun run() {
            if (closed) return
            if (!pending) {
                pending = true
                try {
                    sdk.getMethod("evaluateJavascript", String::class.java, ValueCallback::class.java).invoke(web,
                        "JSON.stringify({closed:window.pqPopupClosed===true,size:window.pqPopupSize||null})", ValueCallback<String?> { value ->
                            pending = false
                            if (!closed) runCatching {
                                val decoded = org.json.JSONTokener(value ?: "null").nextValue()
                                val result = when(decoded) { is String -> JSONObject(decoded);is JSONObject -> decoded;else -> return@runCatching }
                                if (result.optBoolean("closed")) { close(); return@runCatching }
                                result.optJSONObject("size")?.let { size ->
                                    val height = (size.optDouble("height", 72.0) * density).toInt()
                                        .coerceIn(Theme.dp(activity,48), maximum.coerceAtLeast(Theme.dp(activity,48)))
                                    if (height != lastHeight) {
                                        lastHeight = height; view.layoutParams = FrameLayout.LayoutParams(-1,height); surface.updateSize()
                                    }
                                }
                            }.onFailure { error -> if (error is Exception) report(error) }
                        })
                } catch (error: Exception) { pending = false; report(error); close(); return }
            }
            if (!closed) main.postDelayed(this, 100)
        }
    }
    init {
        view.addOnAttachStateChangeListener(object:View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v:View)=Unit
            override fun onViewDetachedFromWindow(v:View){if(!closed)close()}
        })
    }
    fun show() {
        try {
            val settings = checkNotNull(sdk.getMethod("getSettings").invoke(web))
            settings.javaClass.getMethod("setJavaScriptEnabled", Boolean::class.javaPrimitiveType).invoke(settings,true)
            settings.javaClass.getMethod("setDomStorageEnabled", Boolean::class.javaPrimitiveType).invoke(settings,false)
            surface.inputMethodMode=android.widget.PopupWindow.INPUT_METHOD_NEEDED
            view.isFocusableInTouchMode=true
            view.setOnKeyListener { _,code,event ->
                if(code==KeyEvent.KEYCODE_ESCAPE || code==KeyEvent.KEYCODE_BACK) {
                    if(event.action==KeyEvent.ACTION_UP)close()
                    true
                } else false
            }
            surface.setOnDismissListener { close() }
            surface.show()
            sdk.getMethod("onResume").invoke(web)
            sdk.getMethod("loadUrl", String::class.java).invoke(web,url)
            main.post(poll)
        } catch (error: Exception) { close(); throw error }
    }
    override fun close() {
        if (closed) return
        closed = true; main.removeCallbacks(poll)
        surface.setOnDismissListener(null); surface.dismissImmediately()
        try { sdk.getMethod("evaluateJavascript",String::class.java,ValueCallback::class.java)
            .invoke(web,"dispatchEvent(new Event('pagehide'))",null) }
        catch (error: Exception) { report(error) }
        finally {
            try { ExtensionProcessSessions.releasePopup(id,url) }
            catch(error:Exception) { report(error) }
            finally {
                try { sdk.getMethod("stopLoading").invoke(web) }
                catch(error:Exception) { report(error) }
                finally {
                    content.removeView(view)
                    try { sdk.getMethod("destroy").invoke(web) }
                    catch(error:Exception) { report(error) }
                    finally { dismissed() }
                }
            }
        }
    }
}
