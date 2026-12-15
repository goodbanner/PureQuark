package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier

/** Resolve typed contracts on the loaded core, never an obfuscated field name or native offset. */
internal class NativeLifecycleTargets(val contents: Any) {
    private val loader: ClassLoader = checkNotNull(contents.javaClass.classLoader)
    val proxy: Class<*> = loader.loadClass("org.chromium.content.browser.webcontents.WebContentsObserverProxy")
    val navigation: Class<*> = loader.loadClass("org.chromium.content_public.browser.NavigationHandle")
    val frame: Class<*> = loader.loadClass("org.chromium.content.browser.framehost.RenderFrameHostImpl")
    private val contentsField = uniqueField(navigation, "org.chromium.content_public.browser.WebContents")
    private val proxyField = uniqueField(contents.javaClass, proxy.name)
    private val urlFields = navigation.declaredFields.filter { it.type.name == "org.chromium.url.GURL" && !Modifier.isStatic(it.modifiers) }
        .onEach { it.isAccessible = true }
    private val urlText = uniqueField(loader.loadClass("org.chromium.url.GURL"), String::class.java.name)

    fun currentProxy(): Any? = proxyField.get(contents)
    fun ownsNavigation(value: Any?): Boolean = value != null && navigation.isInstance(value) && contentsField.get(value) === contents
    fun urls(value: Any): List<String> = urlFields.mapNotNull { field -> field.get(value)?.let { urlText.get(it) as? String } }.distinct()
    fun disposalMethods(): List<Method> = contents.javaClass.declaredMethods.filter {
        it.name in setOf("destroy", "clearNativePtr") && it.returnType == Void.TYPE && it.parameterCount == 0
    }.onEach { it.isAccessible = true }
    fun destroyed(): Boolean? = contents.javaClass.methods.singleOrNull {
        it.name == "isDestroyed" && it.returnType == Boolean::class.javaPrimitiveType && it.parameterCount == 0
    }?.invoke(contents) as? Boolean
    fun methods(): List<Method> = proxy.declaredMethods.filter { method ->
        method.returnType == Void.TYPE && when (method.name) {
            "renderFrameCreated", "renderFrameDeleted" -> method.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
            "didStartNavigation", "didFinishNavigation", "didStartNavigationInPrimaryMainFrame", "didFinishNavigationInPrimaryMainFrame" ->
                method.parameterTypes.contentEquals(arrayOf(navigation))
            "primaryMainFrameRenderProcessGone", "renderProcessGone" -> method.parameterCount == 1 &&
                    method.parameterTypes[0] in setOf(Int::class.javaPrimitiveType, Boolean::class.javaPrimitiveType)
            "webContentsDestroyed", "destroy" -> method.parameterCount == 0
            else -> false
        }
    }.onEach { it.isAccessible = true }
    fun navigationMethods(): List<Method> = navigation.declaredMethods.filter { method ->
        method.returnType == Void.TYPE && when (method.name) {
            "didStart" -> method.parameterTypes.lastOrNull()?.name == "org.chromium.content_public.browser.WebContents" &&
                    method.parameterTypes.firstOrNull()?.name == "org.chromium.url.GURL"
            "didFinish" -> method.parameterTypes.lastOrNull()?.name == "org.chromium.content_public.browser.Page" &&
                    method.parameterTypes.firstOrNull()?.name == "org.chromium.url.GURL"
            "release" -> method.parameterCount == 0
            else -> false
        }
    }.onEach { it.isAccessible = true }
    fun create(): Method = frame.declaredMethods.singleOrNull { method ->
        method.name == "create" && Modifier.isStatic(method.modifiers) && method.returnType == frame &&
                method.parameterTypes.map { it.name } == listOf("long", "org.chromium.content.browser.framehost.RenderFrameHostDelegate", "boolean", "int", "int")
    }?.apply { isAccessible = true } ?: error("Native frame creation contract missing or ambiguous")
    fun clear(): Method = frame.declaredMethods.single { it.name == "clearNativePtr" && it.parameterCount == 0 && it.returnType == Void.TYPE }
        .apply { isAccessible = true }
    fun checkContracts() {
        val callbacks = methods()
        check(callbacks.count { it.name == "renderFrameCreated" } == 1 && callbacks.count { it.name == "renderFrameDeleted" } == 1)
        check(navigationMethods().groupingBy { it.name }.eachCount() == mapOf("didStart" to 1, "didFinish" to 1, "release" to 1))
        create(); clear()
    }
    private fun uniqueField(type: Class<*>, name: String): Field =
        generateSequence(type) { it.superclass }.take(8).flatMap { it.declaredFields.asSequence() }
            .singleOrNull { !Modifier.isStatic(it.modifiers) && it.type.name == name }
            ?.apply { isAccessible = true } ?: error("Native typed field missing or ambiguous: $name")
}
