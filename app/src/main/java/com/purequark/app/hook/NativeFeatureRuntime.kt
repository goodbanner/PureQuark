package com.purequark.app.hook

import android.content.Context
import android.util.Log
import com.purequark.app.compat.DexResolutionDeferred
import com.purequark.app.compat.DexScanRuntime
import com.purequark.app.config.ModuleSettings
import com.purequark.app.debug.StartupPerformance
import com.purequark.app.feature.device.TabletIdentityHook
import com.purequark.app.feature.popup.PopupDiagnosticsHook
import com.purequark.app.feature.popup.PopupRuntimeHook
import com.purequark.app.feature.theme.ThemeLockHook
import com.purequark.app.feature.video.VideoFeature
import com.purequark.app.feature.browser.BrowserFeature

/** Own persistent installers so a scan completion cannot duplicate installed hook groups. */
internal class NativeFeatureRuntime(private val module: ModuleMain, private val context: Context,
                                    private val loader: ClassLoader) {
    private val settings = ModuleSettings.fromHost(context).snapshot()
    private val theme = ThemeLockHook(module, loader)
    private val tablet = TabletIdentityHook(module, loader)
    private val video = VideoFeature(module, loader)
    private val popup = PopupRuntimeHook(module, loader)
    private val diagnostics = PopupDiagnosticsHook(module, loader)
    private val browser = BrowserFeature(module, context, loader)
    private val installed = mutableSetOf<String>()

    fun install() {
        once("browser.host") { browser.install() }
        if (settings.themeLocking) once("theme") { theme.install(context) }
        if (settings.tabletIdentity) once("tablet") { tablet.install(context) }
        // Video and popup track independently reversible subgroups themselves.
        video.install(context)
        popup.install(context)
        if (settings.detailedLogging) once("popup_diagnostics") { diagnostics.install(context) }
        if (settings.downloadEnhance) once("download") {
            module.ensureDownloadEnhance(DexScanRuntime.foregroundActivity() ?: context, loader)
        }
    }

    private fun once(id: String, action: () -> Unit) {
        if (id in installed) return
        try {
            StartupPerformance.measure(module, "startup.$id", action)
            installed += id
            module.record(Log.INFO, ModuleMain.TAG, "FEATURE_INSTALLED id=$id resolution=cache")
        } catch (deferred: DexResolutionDeferred) {
            DexScanRuntime.awaitTarget(id)
            module.record(Log.INFO, ModuleMain.TAG, "FEATURE_DEFERRED id=$id target=${deferred.key}")
        } catch (error: Throwable) {
            module.record(Log.WARN, ModuleMain.TAG, "FEATURE_INSTALL_FAILED id=$id type=${error.javaClass.simpleName}")
        }
    }
}
