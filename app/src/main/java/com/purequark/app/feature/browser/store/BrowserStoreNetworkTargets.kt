package com.purequark.app.feature.browser.store

import com.purequark.app.compat.DexLocator
import java.lang.reflect.Method
import java.lang.reflect.Modifier

internal class BrowserStoreNetworkTargets private constructor(
    val request: Method, val response: Method,
    val requestUrl: Method, val requestExtra: Method, val requestHeaders: Method,
    val removeHeader: Method, val setHeader: Method,
    val responseUrl: Method, val responseExtra: Method, val responseHeaders: Method, val status: Method,
) {
    companion object {
        fun resolve(dex: DexLocator, loader: ClassLoader): BrowserStoreNetworkTargets {
            val sdk = loader.loadClass("com.uc.webview.export.WebView")
            val delegate = loader.loadClass("com.uc.webview.export.extension.INetworkDelegate")
            val request = loader.loadClass($$"com.uc.webview.export.extension.INetworkDelegate$IRequestData")
            val response = loader.loadClass($$"com.uc.webview.export.extension.INetworkDelegate$IResponseData")
            fun valid(type: Class<*>): Boolean = type.superclass == delegate && !Modifier.isAbstract(type.modifiers) &&
                type.name.startsWith("com.uc.nezha.adapter.impl.") && type.declaredMethods.any {
                    it.name == "onBeforeSendRequest" && it.returnType == Void.TYPE &&
                        it.parameterTypes.contentEquals(arrayOf(sdk, request))
                } && type.declaredMethods.any {
                    it.name == "onResponseReceived" && it.returnType == Void.TYPE &&
                        it.parameterTypes.contentEquals(arrayOf(sdk, response))
                }
            val direct = runCatching { loader.loadClass("com.uc.nezha.adapter.impl.h") }.getOrNull()?.takeIf(::valid)
            val host = direct ?: dex.resolveClass("browser.store.network.v1", ::valid) { bridges -> with(dex) {
                strings(bridges, "uc-exwv-id").mapNotNull { it.reflect()?.declaringClass }
            } }
            fun method(name: String, data: Class<*>) = host.getDeclaredMethod(name, sdk, data).apply { isAccessible = true }
            return BrowserStoreNetworkTargets(method("onBeforeSendRequest", request), method("onResponseReceived", response),
                request.getMethod("getUrl"), request.getMethod("getExtraInfo"), request.getMethod("getHeaders"),
                request.getMethod("removeHeader", String::class.java), request.getMethod("setHeader", String::class.java, String::class.java),
                response.getMethod("getUrl"), response.getMethod("getExtraInfo"), response.getMethod("getHeaders"), response.getMethod("getStatusCode"))
        }
    }
}
