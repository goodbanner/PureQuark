package com.purequark.app.debug.browser.userscript

import android.app.Activity
import java.lang.reflect.Method

/** Stable SDK contract only. No native offsets, guessed Map keys, or version table. */
internal class UserScriptProbeTargets(activity: Activity, private val token: String, private val port: Int) {
    private val sdk = activity.classLoader.loadClass("com.uc.webview.export.extension.Sdk2CoreHost")
    private val core: Any = checkNotNull(sdk.getMethod("impl").invoke(null))
    private val update = resolve("updateUserScript", String::class.java, HashMap::class.java)
    private val remove = resolve("removeUserScript", String::class.java)
    private val id = "purequark_probe_$token"
    private var registered = false

    fun apply(case: UserScriptProbeCase) {
        if (case == UserScriptProbeCase.REMOVED) { close(); return }
        // updateUserScript mutates script into byte[]; every invocation needs a fresh Map.
        val values = hashMapOf<String, Any>(
            "script" to UserScriptProbePages.injection(token, case.key, port),
            "white_list" to ArrayList(UserScriptProbePolicy.whitelist(token, port, case)),
            "black_list" to ArrayList(UserScriptProbePolicy.blacklist(token, port, case)),
            "timing" to case.timing,
            "frames" to (if (case.allFrames) "2" else "1"),
            "isolate_js_context" to (if (case.isolated) "1" else "0"),
        )
        registered = true
        update.invoke(core, id, values)
    }

    fun close() {
        if (!registered) return
        remove.invoke(core, id)
        registered = false
    }

    private fun resolve(name: String, vararg parameters: Class<*>): Method =
        (core.javaClass.methods.singleOrNull {
            it.name == name && it.returnType == Void.TYPE && it.parameterTypes.contentEquals(parameters)
        } ?: error("UC user-script contract is missing or ambiguous: $name")).apply { isAccessible = true }
}
