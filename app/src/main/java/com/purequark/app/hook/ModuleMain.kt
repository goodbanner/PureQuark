package com.purequark.app.hook

import android.util.Log
import com.purequark.app.feature.device.TabletIdentityHook
import com.purequark.app.feature.popup.PopupDiagnosticsHook
import com.purequark.app.feature.popup.PopupRuntimeHook
import com.purequark.app.feature.video.VideoOptionsHook
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam

/** Modern libxposed API 102 entry. */
class ModuleMain : XposedModule() {
    private var processName: String? = null
    private var entry: EntryHook? = null

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.processName
        log(Log.INFO, TAG, "MODULE_LOADED process=$processName api=$apiVersion")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != HOST || processName != HOST ||
            !param.isFirstPackage || entry != null
        ) return

        // Network identity is independent of the Flutter entry and popup patches.
        try {
            TabletIdentityHook(this, param.classLoader).install()
        } catch (error: Throwable) {
            log(Log.ERROR, TAG, "TABLET_HOOK_INSTALL_FAILED; identity unchanged", error)
        }

        try {
            VideoOptionsHook(this, param.classLoader).install()
        } catch (error: Throwable) {
            log(Log.ERROR, TAG, "VIDEO_HOOK_INSTALL_FAILED; player unchanged", error)
        }

        try {
            PopupRuntimeHook(this, param.classLoader).install()
        } catch (error: Throwable) {
            log(Log.WARN, TAG, "POPUP_RUNTIME_INSTALL_FAILED type=${error.javaClass.simpleName}")
        }

        try {
            PopupDiagnosticsHook(this, param.classLoader).install()
        } catch (error: Throwable) {
            log(Log.WARN, TAG, "POPUP_DIAG_INSTALL_FAILED type=${error.javaClass.simpleName}")
        }

        try {
            val hook = EntryHook(this, param.classLoader)
            entry = hook
            hook.install()
            log(Log.INFO, TAG, "HOOKS_INSTALLED; target=10.22.5.1200; awaiting personal page")
        } catch (error: Throwable) {
            entry = null
            log(Log.ERROR, TAG, "HOOK_INSTALL_FAILED; page unchanged", error)
        }
    }

    companion object {
        internal const val HOST = "com.quark.browser"
        internal const val TAG = "PureQuark"
    }
}
