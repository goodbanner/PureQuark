package com.purequark.app.feature.device

import android.content.Context
import android.util.Log
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.SubtitleSizeTargets
import com.purequark.app.compat.TabletTargets
import com.purequark.app.config.ModuleSettings
import com.purequark.app.debug.StartupPerformance
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.concurrent.atomic.AtomicInteger

/**
 * Keep pad request identity and host tablet branches, except subtitle font sizing.
 * Host font calculations use the real device check, without changing size settings.
 * Settings are read once at startup; no display configuration or persistent host
 * tablet flags are rewritten.
 */
internal class TabletIdentityHook(
    private val module: ModuleMain,
    private val loader: ClassLoader,
) {
    private val accountSigning = ThreadLocal<Boolean>()
    private val subtitleSizing = ThreadLocal<Boolean>()
    private val sizeSamples = AtomicInteger()
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private var configured = false
    @Volatile private var enabled = false

    fun install(context: Context) {
        if (configured || context.packageName != ModuleMain.HOST) return
        configured = true
        if (!ModuleSettings.fromHost(context).snapshot().tabletIdentity) return
        runCatching { installTargets(context) }.onFailure { error ->
            enabled = false
            handles.asReversed().forEach { handle ->
                try { handle.unhook() } catch (_: Throwable) { /* Continue rollback. */ }
            }
            handles.clear()
            module.record(Log.WARN, ModuleMain.TAG, "TABLET_TARGETS_UNRESOLVED", error)
        }
    }

    private fun installTargets(context: Context) {
        val locator = DexLocator.get(context, loader, module)
        val (targets, sizes) = locator.batch {
            val tablet = TabletTargets.resolve(locator)
            tablet to StartupPerformance.measure(module, "tablet.subtitle_size") {
                SubtitleSizeTargets.resolve(locator, tablet.contextual)
            }
        }
        // Install the narrow scope before enabling spoofing. On any failure,
        // install() rolls back this entire group rather than changing host sizes.
        for ((index, method) in sizes.withIndex()) {
            intercept(method, "subtitle_size_$index") { chain ->
                val previous = subtitleSizing.get()
                subtitleSizing.set(true)
                try {
                    chain.proceed()
                } finally {
                    if (previous == null) subtitleSizing.remove() else subtitleSizing.set(previous)
                }
            }
        }
        for (method in listOf(targets.simple, targets.contextual)) {
            intercept(method, "is_pad_${method.name}") { chain ->
                if (enabled && subtitleSizing.get() != true) true else {
                    // Calling the host preserves true tablets and its own caching.
                    val original = chain.proceed()
                    if (enabled && subtitleSizing.get() == true && sizeSamples.getAndIncrement() < 6) {
                        module.detail("SUBTITLE_SIZE_DEVICE originalPad=$original forced=false scope=font_calculation")
                    }
                    original
                }
            }
        }
        intercept(targets.identity, "dt") { chain ->
            val original = chain.proceed()
            if ((accountSigning.get() ?: enabled) &&
                (chain.getArg(0) as? String).equals("dt", ignoreCase = true) &&
                (original == "phone" || original == "fold" || original == "pad")
            ) "pad" else original
        }
        intercept(targets.signing, "account_sign") { chain ->
            val previous = accountSigning.get()
            accountSigning.set(enabled)
            try {
                chain.proceed()
            } finally {
                if (previous == null) accountSigning.remove() else accountSigning.set(previous)
            }
        }
        intercept(targets.account, "account_dt") { chain ->
            val original = chain.proceed()
            if (accountSigning.get() != true) original else {
                // Copy known phone identities before signing; leave the host map intact.
                try {
                    val parameters = original as? HashMap<*, *>
                    val type = parameters?.get("dt")
                    if (parameters != null && (type == "phone" || type == "fold")) {
                        HashMap<Any?, Any?>(parameters).apply { put("dt", "pad") }
                    } else original
                } catch (_: Throwable) {
                    original
                }
            }
        }
        enabled = true
        module.detail("SUBTITLE_SIZE_INSTALLED revision=1 scopes=${sizes.size} policy=host_device_check sizeSettings=unchanged")
    }

    private fun intercept(method: Method, id: String, action: (XposedInterface.Chain) -> Any?) {
        method.isAccessible = true
        handles += module.hook(method)
            .setId("purequark.tablet.$id")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }
}
