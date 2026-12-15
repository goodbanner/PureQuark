package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.os.Looper
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface

/** Observe host bridge copies without changing arguments, annotation filters or registration. */
internal class NativeBridgeCopyProbe(
    private val ownership: NativeOwnershipProbe,
    bridge: Any,
    private val name: String,
    private val admit: (Any, String) -> Int,
    private val report: (String) -> Unit,
) {
    @Volatile private var bridge: Any? = bridge
    @Volatile private var closed = false
    private var remove: (() -> Unit)? = null
    private var installed = false
    private var unhooked = true
    private var matched = 0
    private var returned = 0
    private var failures = 0
    private var offMain = 0
    private var admitted = 0

    fun install(module: ModuleMain) {
        check(!closed && !installed)
        val handle = module.hook(ownership.registrationMethod())
            .setId("purequark.debug.browser.bridge_copy")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                // Reject other bridges before inspecting any receiver fields.
                val expected = bridge
                if (closed || expected == null || chain.getArg(0) !== expected || chain.getArg(1) != name)
                    chain.proceed()
                else {
                    val receiver = chain.thisObject
                    val arguments = chain.args.toTypedArray()
                    val onMain = Looper.myLooper() === Looper.getMainLooper()
                    try { capture(receiver, arguments, "before", onMain) }
                    catch (_: Throwable) { /* Diagnostics must not interrupt host registration. */ }
                    val value = chain.proceed()
                    try { capture(receiver, arguments, "after", onMain) }
                    catch (_: Throwable) { /* Preserve the original result even if logging fails. */ }
                    value
                }
            }
        remove = { handle.unhook() }
        installed = true
        report("stage=bridge_copy_installed mutation=none objectMatch=identity reverseCheck=view_and_holder")
    }

    @Synchronized
    private fun capture(receiver: Any?, arguments: Array<Any?>, stage: String, onMain: Boolean) {
        val expected = bridge
        if (closed || expected == null || arguments.getOrNull(0) !== expected || arguments.getOrNull(1) != name) return
        if (stage == "before") matched++ else returned++
        if (!onMain) { if (stage == "before") offMain++; return }
        if (matched > 16) {
            if (stage == "before") { failures++; report("stage=bridge_copy_rejected reason=copy_budget") }
            return
        }
        try {
            val generation = admit(checkNotNull(receiver) { "copied_receiver_unavailable" }, "bridge_copy_$stage")
            admitted = maxOf(admitted, generation)
            val annotation = (arguments.getOrNull(2) as? Class<*>)?.name
            val kind = when (annotation) {
                "android.webkit.JavascriptInterface" -> "android"
                "com.uc.webview.export.JavascriptInterface" -> "uc"
                else -> "other"
            }
            report("stage=bridge_copy_$stage generation=$generation reverseCheck=passed annotation=$kind " +
                "originalReturned=${stage == "after"} registrationSuccess=not_inferred")
        } catch (error: Throwable) {
            failures++
            val reason = error.message?.takeIf { Regex("[a-z_]{1,64}").matches(it) } ?: error.javaClass.simpleName
            report("stage=bridge_copy_rejected observedAt=$stage reason=$reason")
        }
    }

    @Synchronized
    fun close(): Boolean {
        if (closed) return unhooked
        closed = true
        bridge = null
        try { remove?.invoke() } catch (_: Throwable) { unhooked = false }
        remove = null
        return unhooked
    }

    @Synchronized
    fun summary(): String = "copyInstalled=$installed copyMatched=$matched copyReturned=$returned " +
        "copyFailures=$failures copyOffMain=$offMain copyMaxGeneration=$admitted copyUnhooked=$unhooked"
}
