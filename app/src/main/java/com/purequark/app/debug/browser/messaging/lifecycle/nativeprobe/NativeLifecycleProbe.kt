package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.os.Looper
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.IdentityHashMap

/** Passive hooks accept only bounded generations proven through the dedicated SDK object. */
internal class NativeLifecycleProbe private constructor(
    private val module: ModuleMain,
    private val ownership: NativeOwnershipProbe,
    private val report: NativeLifecycleReport,
    bridge: Any,
    bridgeName: String,
) {
    private val registry = NativeOwnerRegistry(ownership, report::ownership)
    private val targets = registry.initial
    private val copies = NativeBridgeCopyProbe(ownership, bridge, bridgeName, registry::copied, report::ownership)
    private val removers = mutableListOf<() -> Unit>()
    private val frames = IdentityHashMap<Any, NativeOwnerRegistry.Owner>()
    @Volatile private var closed = false
    private var closing = false
    private var depth = 0
    private var frameObserver: ((Boolean, Int, Pair<Int, Int>) -> Unit)? = null

    fun observeFrames(observer: ((Boolean, Int, Pair<Int, Int>) -> Unit)?) { frameObserver = observer }

    private fun install() {
        check(Looper.myLooper() === Looper.getMainLooper())
        val proxyMethods = targets.methods()
        val navigationMethods = targets.navigationMethods()
        try {
            proxyMethods.forEach { method -> observe(method) { receiver, args, _, owner, nesting ->
                if (owner != null) {
                    if (method.name in setOf("renderFrameCreated", "renderFrameDeleted")) try {
                        frameObserver?.invoke(method.name == "renderFrameCreated", owner.generation, (args[0] as Int) to (args[1] as Int))
                    } catch (_: Throwable) { report.error() }
                    val navigation = args.firstOrNull()?.takeIf { targets.navigation.isInstance(it) }
                    report.event(method.name, navigation, navigation?.let(owner.targets::urls).orEmpty(),
                        if (method.name in setOf("renderFrameCreated", "renderFrameDeleted")) (args[0] as Int) to (args[1] as Int) else null,
                        receiver = receiver, depth = nesting, generation = owner.generation)
                }
            } }
            navigationMethods.forEach { method -> observe(method) { receiver, _, _, owner, nesting ->
                if (owner != null) report.event(method.name, receiver, owner.targets.urls(checkNotNull(receiver)),
                    receiver = receiver, depth = nesting, generation = owner.generation)
            } }
            targets.disposalMethods().forEach { method -> observe(method) { receiver, _, _, owner, nesting ->
                if (owner != null) report.event("webContents_${method.name}", null,
                    receiver = receiver, depth = nesting, generation = owner.generation)
            } }
            observe(targets.create()) { _, _, value, owner, nesting ->
                if (owner != null && value != null) {
                    check(frames.containsKey(value) || frames.size < 128) { "frame_wrapper_budget" }
                    frames[value] = owner
                    report.event("frameWrapperCreated", value, frameObject = true,
                        receiver = value, depth = nesting, generation = owner.generation)
                }
            }
            observe(targets.clear()) { receiver, _, _, owner, nesting ->
                if (owner != null && frames.remove(receiver) != null)
                    report.event("clearNativePtr", receiver, frameObject = true,
                        receiver = receiver, depth = nesting, generation = owner.generation)
            }
            try { copies.install(module) }
            catch (error: Throwable) { report.ownership("stage=bridge_copy_unavailable reason=${error.javaClass.simpleName}") }
            report.installed(proxyMethods.map { it.name }, navigationMethods.map { it.name })
            sampleOwnership("installed")
        } catch (error: Throwable) { close(); throw error }
    }

    private fun match(receiver: Any?, args: Array<Any?>, method: String): NativeOwnerRegistry.Owner? =
        registry.match(receiver, args, method) ?: frames[receiver]

    private fun observe(method: Method, receive: (Any?, Array<Any?>, Any?, NativeOwnerRegistry.Owner?, Int) -> Unit) {
        val handle = module.hook(method).setId("purequark.debug.browser.native_lifecycle.${removers.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val receiver = chain.thisObject
                val args = chain.args.toTypedArray()
                val onMain = Looper.myLooper() === Looper.getMainLooper()
                val nesting = if (onMain) ++depth else 0
                try {
                    val before = if (!closed && onMain) try {
                        report.dispatch(method.name, "entered")
                        registry.refresh("callback_before")
                        match(receiver, args, method.name)
                    } catch (_: Throwable) { report.error(); null } else null
                    val value = chain.proceed()
                    if (!closed) {
                        if (!onMain) {
                            report.dispatch(method.name, "entered")
                            report.dispatch(method.name, "off_main")
                        } else try {
                            registry.refresh("callback_after")
                            val owner = before ?: match(receiver, args, method.name)
                            report.dispatch(method.name, if (owner == null) "filtered" else "owned")
                            if (before == null && owner != null) report.dispatch(method.name, "matched_after_call")
                            receive(receiver, args, value, owner, nesting)
                        } catch (_: Throwable) { report.error() }
                    }
                    value
                } finally { if (onMain) depth-- }
            }
        removers += { handle.unhook() }
    }

    fun sampleOwnership(stage: String) {
        if (!closed) {
            registry.refresh(stage)
            try { report.ownership(ownership.snapshot(stage)) }
            catch (error: Throwable) { report.ownership("stage=$stage route=${error.javaClass.simpleName} snapshot=failed") }
        }
    }
    fun boundary(next: Int) {
        if (!closed) { sampleOwnership("boundary_$next"); report.boundary(next) }
    }
    fun disposalState(): Pair<Boolean?, String> = registry.disposal()
    fun destroying() {
        if (!closed && !closing) {
            closing = true
            boundary(99)
            copies.close()
            registry.seal()
        }
    }
    fun close() {
        if (closed) return
        sampleOwnership("observation_end")
        val disposal = registry.disposal()
        val summary = registry.summary()
        closed = true
        var unhooked = copies.close()
        removers.asReversed().forEach { try { it() } catch (_: Throwable) { unhooked = false } }
        removers.clear(); frames.clear(); registry.clear(); frameObserver = null
        report.closed(unhooked, "$summary ${copies.summary()} allDestroyed=${disposal.first ?: "unknown"} destroyedStates=${disposal.second}")
    }

    companion object {
        fun install(module: ModuleMain, ownership: NativeOwnershipProbe, bridge: Any, bridgeName: String, classify: (String) -> String?): NativeLifecycleProbe =
            NativeLifecycleProbe(module, ownership, NativeLifecycleReport(classify), bridge, bridgeName).also { it.install() }
    }
}
