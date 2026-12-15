package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.os.Handler
import android.os.Looper
import android.util.Log
import com.purequark.app.debug.ModuleLog
import com.purequark.app.debug.browser.BrowserProbeTargets
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.util.IdentityHashMap

/** Manual session bridge: fixed diagnostics only; native callback metadata stays opaque. */
internal class NativeRouteProbe(
    private val module: ModuleMain, private val target: BrowserProbeTargets, private val main: Handler,
    private val capability: String, private val control: String, private val classify: (String) -> String?,
) {
    private val ledger = NativeRouteLedger(::log)
    private val contexts = IdentityHashMap<Thread, List<Int>>()
    @Volatile private var bridge: NativeRouteBridge? = null
    private var removeHook: (() -> Unit)? = null
    @Volatile private var closed = false
    private var unhooked = true
    private var received = 0

    fun install() {
        check(Looper.myLooper() === Looper.getMainLooper())
        val value = NativeRouteBridge(target.webView.javaClass.classLoader!!, ::receive) { stage ->
            log("PREPARE", "stage=$stage buffer=heap_array")
        }.also { bridge = it }
        val handle = module.hook(value.invocation).setId("purequark.debug.browser.route_context")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val matches = !closed && chain.getArg(0) === value.instance
                val result = chain.proceed()
                if (matches) try {
                    synchronized(contexts) {
                        if (!closed) {
                            val tuple = (1..4).map { chain.getArg(it) as Int }
                            if (tuple[0] == -1) contexts.remove(Thread.currentThread())
                            else if (contexts.size < 4 || contexts.containsKey(Thread.currentThread()))
                                contexts[Thread.currentThread()] = tuple
                        }
                    }
                } catch (_: Throwable) { /* Preserve the original callback context setter. */ }
                result
            }
        removeHook = { handle.unhook() }
        try {
            target.addDiagnosticBridge(value.instance, NativeRouteScripts.NAME)
            log("INSTALLED", "source=host_jsinterface callbackContext=true payload=verified scope=dedicated_sdk binding=unproven")
        } catch (error: Throwable) { close(); throw error }
    }

    private fun receive(source: Any, arguments: Array<out Any?>) {
        val value = bridge ?: return
        if (closed || source !== value.instance || arguments.size != 3) return
        val document = arguments[1] as? String ?: return
        val stage = arguments[2] as? String ?: return
        val allowed = if (stage == "main_control") arguments[0] == control
            else stage in setOf("first", "repeat") && arguments[0] == capability
        if (!allowed || document.length != 32) return
        synchronized(contexts) { if (closed || ++received > 64) return }
        val tuple = synchronized(contexts) { contexts[Thread.currentThread()]?.toList() }
        try {
            val snapshot = value.read()
            val path = snapshot.url?.let(classify)
            main.post { if (!closed) ledger.observe(document, stage, path, snapshot, tuple) }
        } catch (error: Throwable) {
            val kind = (error.cause ?: error).javaClass.simpleName.replace(Regex("[^A-Za-z0-9_]"), "_").take(64)
            main.post { if (!closed) ledger.failure(kind) }
        }
    }

    fun frame(created: Boolean, generation: Int, pair: Pair<Int, Int>) { if (!closed) ledger.frame(created, generation, pair) }
    fun unavailable() { if (!closed) ledger.unavailable() }
    fun boundary(next: Int) { if (!closed) ledger.boundary(next) }
    fun summary() { if (!closed) ledger.summary() }
    fun close() {
        if (closed) return
        closed = true
        var removed = true
        try { target.removeDiagnosticBridge(NativeRouteScripts.NAME) } catch (_: Throwable) { removed = false }
        try { removeHook?.invoke() } catch (_: Throwable) { unhooked = false }
        synchronized(contexts) { contexts.clear() }
        bridge?.release(); bridge = null; removeHook = null; ledger.clear()
        log("CLOSED", "removeRequested=$removed unhooked=$unhooked")
    }
    private fun log(stage: String, facts: String) {
        val line = "BROWSER_NATIVE_ROUTE_$stage revision=1 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
    }
}
