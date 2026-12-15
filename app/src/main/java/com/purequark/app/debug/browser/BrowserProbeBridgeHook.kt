package com.purequark.app.debug.browser

import android.webkit.JavascriptInterface
import android.webkit.ConsoleMessage
import android.os.Handler
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeRouteProbe
import com.purequark.app.debug.browser.messaging.MessageProbeConsole
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeLifecycleProbe
import com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe.NativeOwnershipProbe
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface

/** Change the annotation filter for this report object only, during its registration call. */
internal object BrowserProbeBridgeHook {
    const val REPORT_NAME = "PureQuarkBrowserProbe"
    private var module: ModuleMain? = null

    fun bind(value: ModuleMain) { module = value }

    fun observeConsole(webView: Any, receive: (ConsoleMessage) -> Boolean): () -> Unit =
        MessageProbeConsole.install(checkNotNull(module) { "Browser probe is not bound" }, webView, receive)

    fun observeLifecycle(ownership: NativeOwnershipProbe, bridge: BrowserProbeBridge, classify: (String) -> String?): NativeLifecycleProbe =
        NativeLifecycleProbe.install(checkNotNull(module) { "Browser probe is not bound" }, ownership, bridge, REPORT_NAME, classify)

    fun routeProbe(target: BrowserProbeTargets, main: Handler, capability: String, control: String, classify: (String) -> String?): NativeRouteProbe =
        NativeRouteProbe(checkNotNull(module), target, main, capability, control, classify)

    fun register(implementation: Any, bridge: Any, name: String,
        captureContents: ((Any) -> Unit)? = null, action: () -> Unit): String {
        val owner = implementation.javaClass.classLoader!!.loadClass("org.chromium.android_webview.AwContents")
        val signature = arrayOf(Any::class.java, String::class.java, Class::class.java)
        val method = owner.declaredMethods.singleOrNull {
            it.returnType == Void.TYPE && it.parameterTypes.contentEquals(signature)
        } ?: error("UC bridge registration is missing or ambiguous")
        method.isAccessible = true
        var matched = 0
        var ucFilter = false
        var captured: Any? = null
        val handle = checkNotNull(module) { "Browser probe is not bound" }.hook(method)
            .setId("purequark.debug.browser.report_annotation")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                if (chain.getArg(0) !== bridge || chain.getArg(1) != name) chain.proceed()
                else {
                    matched++
                    captured = chain.thisObject
                    ucFilter = (chain.getArg(2) as? Class<*>)?.name == "com.uc.webview.export.JavascriptInterface"
                    chain.proceed(chain.args.toTypedArray().also { it[2] = JavascriptInterface::class.java })
                }
            }
        try {
            action()
        } finally {
            handle.unhook()
        }
        check(matched == 1) { "UC report bridge registration was not observed exactly once" }
        captured?.let { captureContents?.invoke(it) }
        return "matched=$matched ucFilter=$ucFilter annotation=android registrationHookReleased=true"
    }
}
