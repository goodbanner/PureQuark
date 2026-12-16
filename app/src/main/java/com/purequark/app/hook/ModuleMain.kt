package com.purequark.app.hook

import android.util.Log
import android.content.Context
import com.purequark.app.debug.ModuleLog
import com.purequark.app.debug.StartupPerformance
import com.purequark.app.debug.browser.BrowserProbeBridgeHook
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.ui.settings.ModuleSettingsBackupActions
import com.purequark.app.ui.components.DebugUi
import com.purequark.app.ui.settings.SettingsAboutInfo
import com.purequark.app.feature.entry.NativeSettingsEntryHook
import com.purequark.app.feature.download.DownloadEnhanceHook
import com.purequark.app.feature.device.QuarkDeviceIdentifiers
import com.purequark.app.hook.runtime.FrameworkRuntimeInfo
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/** Modern libxposed API 102 entry. */
class ModuleMain : XposedModule() {
    private var processName: String? = null
    private var entry: EntryHook? = null
    private var download: DownloadEnhanceHook? = null
    private var nativeFeatures: NativeFeatureRuntime? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        record(Log.INFO, TAG, "MODULE_LOADED process=$processName api=$apiVersion")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != HOST || processName != HOST ||
            !param.isFirstPackage || entry != null
        ) return
        DebugUi.bindModule(moduleApplicationInfo)
        SettingsAboutInfo.bind(moduleApplicationInfo)
        QuarkDeviceIdentifiers.bind(param.classLoader)
        FrameworkRuntimeInfo.bind(
            apiVersion = runCatching { apiVersion }.getOrNull(),
            name = runCatching { frameworkName }.getOrNull(),
            version = runCatching { frameworkVersion }.getOrNull(),
            versionCode = runCatching { frameworkVersionCode }.getOrNull(),
            properties = runCatching { frameworkProperties }.getOrNull(),
        )
        ModuleSettingsBackupActions.bind(this)
        BrowserProbeBridgeHook.bind(this)

        try {
            SettingsEntryHook(this).install()
        } catch (error: Throwable) {
            record(Log.ERROR, TAG, "INDEPENDENT_ENTRY_INSTALL_FAILED", error)
        }
        try {
            NativeSettingsEntryHook(this, param.classLoader).install()
        } catch (error: Throwable) {
            record(Log.WARN, TAG, "NATIVE_SETTINGS_ENTRY_INSTALL_FAILED", error)
        }
        val startup = HostStartup(this) { context ->
            StartupPerformance.measure(this, "startup.configure") {
                installFeature("debug_logging") { ModuleLog.initialize(context, moduleApplicationInfo) }
                StartupPerformance.watchStartup(this)
                val features = NativeFeatureRuntime(this, context.applicationContext ?: context, param.classLoader)
                nativeFeatures = features
                installFeature("debug_scan") {
                    DexScanRuntime.bind(context, param.classLoader, this) { nativeFeatures?.install() }
                }
                features.install()
            }
        }
        try {
            startup.install()
        } catch (error: Throwable) {
            record(Log.ERROR, TAG, "HOST_STARTUP_INSTALL_FAILED", error)
        }

        try {
            val hook = EntryHook(this, param.classLoader)
            entry = hook
            hook.install()
            record(Log.INFO, TAG, "HOOKS_INSTALLED; adapter=auto; awaiting Flutter initialization")
        } catch (error: Throwable) {
            entry = null
            record(Log.ERROR, TAG, "HOOK_INSTALL_FAILED; page unchanged", error)
        }
    }

    internal fun record(priority: Int, tag: String, message: String, error: Throwable? = null) {
        if (error == null) log(priority, tag, message) else log(priority, tag, message, error)
        ModuleLog.write(priority, message, error)
    }

    internal fun detail(message: String) {
        ModuleLog.detail(message) { priority, value -> record(priority, TAG, value) }
    }

    @Synchronized internal fun ensureDownloadEnhance(context: Context, loader: ClassLoader) {
        val hooks = download ?: DownloadEnhanceHook(this, loader).also { download = it }
        hooks.install(context)
    }

    private fun installFeature(name: String, action: () -> Unit) {
        try {
            StartupPerformance.measure(this, "startup.$name", action)
            record(Log.INFO, TAG, "FEATURE_CONFIGURED name=$name")
        } catch (error: Throwable) {
            record(Log.ERROR, TAG, "FEATURE_CONFIG_FAILED name=$name", error)
        }
    }

    companion object {
        internal const val HOST = "com.quark.browser"
        internal const val TAG = "PureQuark"
    }
}
