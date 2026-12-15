package com.purequark.app.feature.browser.host

import android.view.View
import android.widget.FrameLayout
import java.lang.reflect.Method

internal class BrowserHostTargets(val window: Class<*>, val pageTransition: Method? = null) {
    val pageRoot: Method = window.getMethod("getWebPageRootLayer")
    val page: Method = window.getMethod("getWebPageLayer")
    private val url = window.getMethod("getUrl")
    private val current = window.getMethod("isCurrentWindow")
    private val home = window.getMethod("isInHomePage")
    private val destroyed = window.getMethod("isDestroyed")
    private val fullscreen = window.getMethod("isVideoFullScreen")
    private val hidden = window.getMethod("isHiddenWebWindow")

    fun root(value: View): FrameLayout? = pageRoot.invoke(value) as? FrameLayout
    fun page(value: View): View? = page.invoke(value) as? View
    fun url(value: View): String = url.invoke(value) as? String ?: ""
    fun active(value: View): Boolean = value.isAttachedToWindow && current.invoke(value) == true &&
            home.invoke(value) == false && destroyed.invoke(value) == false &&
            hidden.invoke(value) == false && fullscreen.invoke(value) == false

    companion object {
        fun valid(type: Class<*>): Boolean = runCatching {
            check(View::class.java.isAssignableFrom(type))
            check(type.getMethod("getWebPageRootLayer").returnType == FrameLayout::class.java)
            check(View::class.java.isAssignableFrom(type.getMethod("getWebPageLayer").returnType))
            check(View::class.java.isAssignableFrom(type.getMethod("getWebView").returnType))
            check(type.getMethod("getUrl").returnType == String::class.java)
            for (name in listOf("isCurrentWindow", "isInHomePage", "isDestroyed", "isVideoFullScreen", "isHiddenWebWindow")) {
                check(type.getMethod(name).returnType == Boolean::class.javaPrimitiveType)
            }
            check(type.declaredMethods.any { it.name == "onWindowStateChange" && it.parameterCount == 1 })
        }.isSuccess
    }
}
