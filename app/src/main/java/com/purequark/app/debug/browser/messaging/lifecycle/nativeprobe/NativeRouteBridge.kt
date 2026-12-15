package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.util.Base64
import dalvik.system.InMemoryDexClassLoader
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Method
import java.nio.ByteBuffer
import java.security.MessageDigest

/** Tiny SDK subclass; the DEX contains no UC stubs and resolves its parent from the host. */
internal class NativeRouteBridge(loader: ClassLoader, callback: (Any, Array<out Any?>) -> Unit,
    prepared: (String) -> Unit = {}) {
    @Volatile private var receive: ((Any, Array<out Any?>) -> Unit)? = callback
    val sdk: Class<*> = loader.loadClass("com.uc.webview.export.extension.JSInterface")
    private val route = loader.loadClass($$"com.uc.webview.export.extension.JSInterface$JSRoute")
    private val id = loader.loadClass("com.uc.webview.export.extension.IRouteID")
    private val getRoute = method(sdk, "getJSRoute", route)
    private val getId = method(route, "getID", id)
    private val idText = method(id, "getID", String::class.java)
    private val getUrl = method(sdk, "getUrl", String::class.java)
    @Volatile private var instanceForCallback: Any? = null
    val instance: Any
    val invocation: Method

    init {
        val bytes = Base64.decode(PAYLOAD, Base64.DEFAULT)
        check(MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) } == SHA)
        prepared("payload_verified")
        // ART obtains array() for non-direct buffers; read-only heap buffers reject that call.
        val buffer = ByteBuffer.wrap(bytes)
        check(buffer.hasArray() && !buffer.isReadOnly)
        prepared("loader_begin")
        val type = InMemoryDexClassLoader(buffer, loader).loadClass("com.purequark.diagnostic.UcRouteBridge")
        check(type.superclass === sdk)
        prepared("loader_ready")
        instance = type.getConstructor(InvocationHandler::class.java).newInstance(InvocationHandler { proxy, _, arguments ->
            if (proxy === instanceForCallback) receive?.invoke(proxy, arguments.orEmpty())
            null
        })
        instanceForCallback = instance
        val implementation = checkNotNull(method(sdk, "getImpl", Any::class.java).invoke(instance))
        invocation = implementation.javaClass.declaredMethods.singleOrNull {
            java.lang.reflect.Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE &&
                it.parameterTypes.contentEquals(arrayOf(Any::class.java, Int::class.javaPrimitiveType,
                    Int::class.javaPrimitiveType, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType))
        }?.apply { isAccessible = true } ?: error("route_invocation_contract")
        prepared("context_contract_ready")
    }

    /** Must run synchronously inside the real JS callback; never on the posted main task. */
    fun read(): Snapshot {
        val first = checkNotNull(getRoute.invoke(instance)) { "route_unavailable" }
        val second = checkNotNull(getRoute.invoke(instance)) { "route_unavailable" }
        val firstId = checkNotNull(getId.invoke(first))
        val secondId = checkNotNull(getId.invoke(second))
        val text = idText.invoke(firstId) as? String ?: error("route_id_unavailable")
        check(text.isNotEmpty() && text.length <= 128) { "route_id_contract" }
        val url = getUrl.invoke(instance) as? String
        return Snapshot(text, text == idText.invoke(secondId), url)
    }

    fun release() { receive = null; instanceForCallback = null }
    data class Snapshot(val id: String, val stable: Boolean, val url: String?)
    private fun method(owner: Class<*>, name: String, result: Class<*>): Method =
        owner.methods.singleOrNull { it.name == name && it.returnType == result && it.parameterCount == 0 }
            ?.apply { isAccessible = true } ?: error("route_sdk_contract")

    private companion object {
        const val SHA = "54704e81129e217c2a7dd6bf58c4d6d73a2e197ac77f2c336b1936cddce92325"
        const val PAYLOAD = "ZGV4CjAzOAA35UaInjuX6f7LW5YQd0a0znR+HViKHbj4BAAAcAAAAHhWNBIAAAAAAAAAADQEAAATAAAAcAAAAAoAAAC8AAAABAAAAOQAAAABAAAAFAEAAAQAAAAcAQAAAQAAADwBAACcAwAAXAEAAN4BAADmAQAA7AEAABICAAA8AgAAbgIAAJ0CAACxAgAAxQIAAOwCAAAIAwAAHAMAAB8DAAAjAwAAKQMAAD4DAABIAwAAUAMAAFgDAAACAAAAAwAAAAQAAAAFAAAABgAAAAcAAAAIAAAACQAAAAsAAAAOAAAAAQAAAAQAAADAAQAACwAAAAgAAAAAAAAADQAAAAgAAADMAQAADAAAAAgAAADYAQAAAQAGAA8AAAABAAMAAAAAAAEAAgARAAAAAwABAAAAAAAGAAAAEAAAAAEAAAARAAAAAwAAAAAAAAAKAAAAHAQAAP4DAAAAAAAAAgACAAEAAACvAQAABgAAAHAQAgAAAFsBAAAOAAUABAAEAAEAtAEAAA4AAABUEAAAJDAJADIEDAISA3JAAwAQIygCDQIAAA4AAAAAAAoAAQABAAsJAQAOAA4DAAAADrQtAAAAAAMAAAAEAAcACQAAAAMAAAAFAAUABQAAAAEAAAAGAAY8aW5pdD4ABExMTEwAJExhbmRyb2lkL3dlYmtpdC9KYXZhc2NyaXB0SW50ZXJmYWNlOwAoTGNvbS9wdXJlcXVhcmsvZGlhZ25vc3RpYy9VY1JvdXRlQnJpZGdlOwAwTGNvbS91Yy93ZWJ2aWV3L2V4cG9ydC9Bc3luY0phdmFzY3JpcHRJbnRlcmZhY2U7AC1MY29tL3VjL3dlYnZpZXcvZXhwb3J0L2V4dGVuc2lvbi9KU0ludGVyZmFjZTsAEkxqYXZhL2xhbmcvT2JqZWN0OwASTGphdmEvbGFuZy9TdHJpbmc7ACVMamF2YS9sYW5nL3JlZmxlY3QvSW52b2NhdGlvbkhhbmRsZXI7ABpMamF2YS9sYW5nL3JlZmxlY3QvTWV0aG9kOwASVWNSb3V0ZUJyaWRnZS5qYXZhAAFWAAJWTAAEVkxMTAATW0xqYXZhL2xhbmcvT2JqZWN0OwAIY2FsbGJhY2sABmludm9rZQAGcmVwb3J0AJ0Bfn5EOHsiYmFja2VuZCI6ImRleCIsImNvbXBpbGF0aW9uLW1vZGUiOiJkZWJ1ZyIsImhhcy1jaGVja3N1bXMiOmZhbHNlLCJtaW4tYXBpIjoyNiwic2hhLTEiOiJhN2FkMThhNzA0NjBiNzk5ZDA0ODJlNDk3YzEwOWE3NWJmN2Y5MWRlIiwidmVyc2lvbiI6IjguMTAuOS1kZXYifQABAAABAgAAAQEBABIAgYAE3AIBAfgCAAACAAAA+AMAAPsDAAAAAAAAAAAAAAEAAAAAAAAAAQAAABAEAAAQAAAAAAAAAAEAAAAAAAAAAQAAABMAAABwAAAAAgAAAAoAAAC8AAAAAwAAAAQAAADkAAAABAAAAAEAAAAUAQAABQAAAAQAAAAcAQAABgAAAAEAAAA8AQAAASAAAAIAAABcAQAAAyAAAAIAAACvAQAAARAAAAMAAADAAQAAAiAAABMAAADeAQAABCAAAAIAAAD4AwAAACAAAAEAAAD+AwAAAxAAAAEAAAAQBAAABiAAAAEAAAAcBAAAABAAAAEAAAA0BAAA"
    }
}
