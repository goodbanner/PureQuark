package com.purequark.app.feature.browser.host

import android.util.Log
import android.view.View
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Executable

internal class BrowserHostHook(private val module: ModuleMain) {
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    fun install(targets: BrowserHostTargets, changed: (View) -> Unit, destroyed: (View) -> Unit) {
        try {
            for (constructor in targets.window.declaredConstructors) after(constructor, changed)
            targets.pageTransition?.let { after(it,changed) }
            for (method in targets.window.declaredMethods) {
                if (method.name in setOf("onAttachedToWindow", "onWindowStateChange", "onVisibilityChanged",
                        "onThemeChanged", "onConfigurationChanged", "onPageFinished", "setHiddenWebWindow",
                    )) after(method, changed)
                if (method.parameterTypes.map { it.name } == listOf("android.view.View", "int",
                        $$"com.uc.webview.export.WebChromeClient$CustomViewCallback")) after(method, changed)
                if (method.name == "destroy" && method.parameterCount == 0) {
                    handles += module.hook(method).setId("purequark.browser.destroy")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                            (chain.thisObject as? View)?.let(destroyed)
                            chain.proceed()
                        }
                }
            }
            module.record(Log.INFO, ModuleMain.TAG, "BROWSER_HOST_INSTALLED revision=1 ui=native")
        } catch (error: Throwable) {
            for (handle in handles.asReversed()) {
                try { handle.unhook() } catch (_: Throwable) { /* Continue rolling back remaining hooks. */ }
            }
            handles.clear()
            throw error
        }
    }
    fun transition(targets:BrowserHostTargets,changed:(View)->Unit) {
        targets.pageTransition?.let { after(it,changed) }
    }
    private fun after(executable: Executable, changed: (View) -> Unit) {
        handles += module.hook(executable).setId("purequark.browser.lifecycle.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                val result = chain.proceed()
                (chain.thisObject as? View)?.let(changed)
                result
            }
    }
}
