package com.purequark.app.debug.browser.messaging

import android.app.Activity
import java.io.Closeable
import java.lang.reflect.Method

/** Reuse the verified SDK contract; fresh Maps because UC rewrites script to byte[]. */
internal class MessageProbeRegistration(activity: Activity, token: String) : Closeable {
    private val sdk: Class<*> = activity.classLoader.loadClass("com.uc.webview.export.extension.Sdk2CoreHost")
    private val core: Any = checkNotNull(sdk.getMethod("impl").invoke(null))
    private val update = resolve("updateUserScript", String::class.java, HashMap::class.java)
    private val remove = resolve("removeUserScript", String::class.java)
    private val id = "purequark_message_$token"
    private var registered = false

    fun apply(policy: MessageProbePolicy) {
        apply(MessageProbeScripts.isolated(policy), MessageProbePolicy.ROLES.map(policy::url))
    }

    fun apply(script: String, urls: List<String>) {
        val values = hashMapOf<String, Any>(
            "script" to script,
            "white_list" to ArrayList(urls),
            "black_list" to arrayListOf<String>(), "timing" to "t0",
            "frames" to "2", "isolate_js_context" to "1",
        )
        registered = true
        update.invoke(core, id, values)
    }

    override fun close() {
        if (registered) { remove.invoke(core, id); registered = false }
    }

    private fun resolve(name: String, vararg parameters: Class<*>): Method =
        (core.javaClass.methods.singleOrNull {
            it.name == name && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(parameters)
        } ?: error("UC message registration contract is missing or ambiguous: $name")).apply { isAccessible = true }
}
