package com.purequark.app.feature.popup

import android.content.Context
import android.util.Log
import com.purequark.app.compat.CmsTargets
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.DexResolutionDeferred
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.config.ModuleSettings
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method

/** Native CMS and webpage rules use the same startup snapshot as other features. */
internal class PopupRuntimeHook(private val module: ModuleMain, private val loader: ClassLoader) {
    private val installed = mutableSetOf<String>()

    fun install(context: Context) {
        if (context.packageName != ModuleMain.HOST) return
        try {
            configure(context)
        } catch (error: Exception) {
            module.record(Log.WARN, ModuleMain.TAG, "POPUP_RUNTIME_CONFIG_FAILED", error)
        }
    }

    @Suppress("DEPRECATION")
    private fun configure(context: Context) {
        val settings = ModuleSettings.fromHost(context).snapshot()
        if (!settings.popupBlocking) return
        if (PopupRules.Rule.entries.any { it.backend == PopupRules.Backend.CMS && settings.blocks(it) }) {
            installGroup("cms") { hooks ->
                // MT: JSApisCloudDriveHandler.j -> o.a(cmsCode). This method returns
                // a cached JSON string with absolute pack_icon paths. Filter only the
                // returned copy, so onMultiDataChanged/cache state and callbacks still run.
                val locator = DexLocator.get(context, loader, module)
                val read = locator.batch { CmsTargets.resolve(locator) }
                hooks.hook(read) { chain ->
                    val original = chain.proceed()
                    if (chain.getArg(0) != PopupCmsFilter.RESOURCE || original !is String) {
                        original
                    } else {
                        try {
                            val filtered = PopupCmsFilter.filter(PopupCmsFilter.RESOURCE, original, settings)
                            if (settings.detailedLogging && filtered.removed > 0) {
                                val rules = filtered.rules.joinToString()
                                hooks.report("POPUP_CMS_FILTERED removed=${filtered.removed} rules=$rules")
                            }
                            filtered.json
                        } catch (error: Exception) {
                            hooks.report("POPUP_CMS_SKIPPED type=${error.javaClass.simpleName}", Log.WARN)
                            original
                        }
                    }
                }
            }
        }
        if (PopupRules.Rule.entries.any { it.backend == PopupRules.Backend.WEB && settings.blocks(it) }) {
            installGroup("web") { PopupWebHook(it, loader, settings).install() }
        }
    }

    private fun installGroup(name: String, install: (PopupHookGroup) -> Unit) {
        if (name in installed) return
        val hooks = PopupHookGroup(module, name)
        try {
            install(hooks)
            installed += name
            hooks.report("POPUP_RUNTIME_INSTALLED group=$name revision=2")
        } catch (error: Throwable) {
            hooks.rollback()
            if (error is DexResolutionDeferred) {
                DexScanRuntime.awaitTarget("popup.$name")
                hooks.report("POPUP_RUNTIME_DEFERRED group=$name", Log.INFO)
                return
            }
            hooks.report("POPUP_RUNTIME_FAILED group=$name type=${error.javaClass.simpleName}", Log.WARN)
        }
    }
}

/** Deduplicate effective methods shared by provider subclasses; bounded, payload-free logging. */
internal class PopupHookGroup(private val module: ModuleMain, private val group: String) {
    private val handles = linkedMapOf<Method, XposedInterface.HookHandle>()
    private val messages = linkedSetOf<String>()

    @Synchronized
    fun hook(method: Method, action: (XposedInterface.Chain) -> Any?) {
        if (method in handles) return
        method.isAccessible = true
        handles[method] = module.hook(method).setId("purequark.popup.$group.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }

    @Synchronized
    fun report(message: String, level: Int = Log.INFO) {
        if (messages.size < 80 && messages.add(message)) {
            if (level >= Log.WARN) module.record(level, ModuleMain.TAG, message) else module.detail(message)
        }
    }

    @Synchronized
    fun rollback() {
        for (handle in handles.values.toList().asReversed()) {
            try {
                handle.unhook()
            } catch (_: Throwable) {
                // Continue removing the other hooks if one handle fails.
            }
        }
        handles.clear()
    }
}
