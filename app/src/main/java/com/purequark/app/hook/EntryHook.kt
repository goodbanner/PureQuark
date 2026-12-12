package com.purequark.app.hook

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.popup.PopupDiagnosticsHook
import com.purequark.app.compat.aot.AotPlan
import com.purequark.app.ui.settings.ModuleSettingsDialog
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.InvocationHandler
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy
import java.util.IdentityHashMap

/**
 * Guarded Dart entry adapter, using only libxposed API 102 hooks.
 * No semantics forcing, hit rectangles, touch interception or generic pop hook.
 * DartEntryLocator validates page ownership, close callbacks and icon argument sites.
 */
internal class EntryHook(
    private val module: ModuleMain,
    private val loader: ClassLoader,
) {
    private val windowClass = runCatching {
        Class.forName("com.ucpro.feature.flutter.FlutterAppWindow", false, loader)
    }.getOrNull()
    private val jniClass =
        Class.forName("io.flutter.embedding.engine.FlutterJNI", false, loader)
    private val callClass = Class.forName("io.flutter.plugin.common.MethodCall", false, loader)
    private val resultClass =
        Class.forName($$"io.flutter.plugin.common.MethodChannel$Result", false, loader)
    private val callMethod = callClass.getField("method")
    private val callArguments = callClass.getField("arguments")
    private val success = resultClass.getMethod("success", Any::class.java)
    private val initCalled = jniClass.getDeclaredField("initCalled").apply { isAccessible = true }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val assetManagers = IdentityHashMap<AssetManager, AssetManager>()
    private var current = WeakReference<View>(null)
    @Volatile private var prepared: QuarkAotPatch.Prepared? = null
    @Volatile private var preparedSettings = ModuleSettings.Snapshot()
    private val initialization = FlutterInitializationHook(module, loader, { initCalled.getBoolean(null) }) { context ->
        val settings = ModuleSettings.fromHost(context).snapshot()
        preparedSettings = settings
        QuarkAotPatch.prepare(module, context, module.moduleApplicationInfo, settings,
            enableEntries = bridgeAvailable && windowClass != null)
    }
    private var detailedLogging = false
    private var popupMappingReported = false
    private var bridgeAvailable = false

    fun install() {
        try {
            // Pausing for Recents/backgrounding does not end the settings session.
            if (windowClass != null) {
                for (name in listOf("onResume", "onDestroy")) {
                    intercept(windowClass.getMethod(name), "window-$name") { chain ->
                        val result = chain.proceed()
                        try {
                            val window = chain.thisObject as View
                            if (name == "onResume") {
                                // Personal and Drive entries send the same private event.
                                // Scope is enforced at the patched button sites; use the
                                // resumed window only to resolve their current Activity.
                                current = WeakReference(window)
                            } else if (current.get() === window) {
                                current.clear()
                                ModuleSettingsDialog.dismiss()
                            }
                        } catch (error: Throwable) {
                            failure("ENTRY_LIFECYCLE_FAILED", error)
                        }
                        result
                    }
                }
            }
            installMessageBridge()
            handles += initialization.install()
            intercept(
                jniClass.getMethod(
                    "init", Context::class.java, String::class.java, String::class.java,
                    Array<String>::class.java, String::class.java, String::class.java,
                    String::class.java, Long::class.javaPrimitiveType!!,
                    Int::class.javaPrimitiveType!!,
                ), "aot-init",
            ) { chain ->
                var replacement: Array<Any?>? = null
                try {
                    if (initCalled.getBoolean(null)) {
                        warn("AOT_SKIPPED reason=already_initialized")
                    } else {
                        val context = chain.getArg(0) as Context
                        val flags = (chain.getArg(3) as Array<*>).map {
                            checkNotNull(it as? String) { "Unexpected Flutter argument" }
                        }
                        check(flags.any { it.startsWith(AOT_ARGUMENT) }) {
                            "Host did not supply an AOT library argument"
                        }
                        val candidate = initialization.prepared(context)
                        // Validate the asset mechanism before enabling the Dart patch.
                        val originalAssets = context.assets
                        val entryAssets = QuarkAotPatch.withEntryAsset(originalAssets, candidate)
                        assetManagers[originalAssets] = entryAssets
                        replacement = chain.args.toTypedArray().also { args ->
                            // Flutter tries these library candidates in order. Retain the
                            // host candidates as fallback if this device rejects the copy.
                            args[3] = (listOf(AOT_ARGUMENT + candidate.library.absolutePath) + flags)
                                .toTypedArray()
                        }
                        prepared = candidate
                        module.record(Log.INFO, ModuleMain.TAG,
                            "AOT_RESOLVED cache=${candidate.fromCache} entries=${candidate.entries.joinToString()} popups=${candidate.popupPatches.applied.joinToString()}")
                        if (candidate.rejectedEntries.isNotEmpty()) {
                            warn("ENTRY_AOT_REJECTED entries=${candidate.rejectedEntries.joinToString()}")
                        }
                        detailedLogging = preparedSettings.detailedLogging
                        val patches = candidate.popupPatches
                        if (patches.rejected.isNotEmpty()) {
                            warn("POPUP_PATCH_REJECTED rules=${patches.rejected.joinToString()}; entry preserved")
                        }
                        if (detailedLogging) {
                            val rules = patches.applied.joinToString()
                            module.detail(
                                "POPUP_AOT_PREPARED rules=$rules master=${preparedSettings.popupBlocking}")
                        }
                    }
                } catch (error: Throwable) {
                    prepared = null
                    failure("AOT_PREPARE_FAILED; using host arguments", error)
                }
                // Do not catch/retry the original native initialization.
                val suppliedArguments = replacement
                if (suppliedArguments == null) chain.proceed() else chain.proceed(suppliedArguments)
            }
            intercept(
                jniClass.getMethod(
                    "runBundleAndSnapshotFromLibrary", String::class.java, String::class.java,
                    String::class.java, AssetManager::class.java, List::class.java,
                    Long::class.javaPrimitiveType!!,
                ), "entry-assets",
            ) { chain ->
                val arguments = entryAssetArguments(chain, 3)
                if (arguments == null) chain.proceed() else chain.proceed(arguments)
            }
            intercept(
                jniClass.getMethod("updateJavaAssetManager", AssetManager::class.java, String::class.java),
                "entry-assets-update",
            ) { chain ->
                val arguments = entryAssetArguments(chain, 0)
                if (arguments == null) chain.proceed() else chain.proceed(arguments)
            }
        } catch (error: Throwable) {
            handles.asReversed().forEach { it.unhook() }
            handles.clear()
            throw error
        }
    }

    private fun installMessageBridge() {
        try {
            val channel = Class.forName("io.flutter.plugin.common.MethodChannel", false, loader)
            val handler = Class.forName($$"io.flutter.plugin.common.MethodChannel$MethodCallHandler", false, loader)
            // Identify the registered channel, not an obfuscated host handler class.
            val name = channel.declaredFields.single {
                it.type == String::class.java && !Modifier.isStatic(it.modifiers)
            }.apply { isAccessible = true }
            intercept(channel.getMethod("setMethodCallHandler", handler), "channel-registration") { chain ->
                val delegate = chain.getArg(0)
                var supplied: Array<Any?>? = null
                if (delegate != null && name.get(chain.thisObject) == UT_CHANNEL) {
                    try {
                        val alreadyWrapped = Proxy.isProxyClass(delegate.javaClass) &&
                                Proxy.getInvocationHandler(delegate) is EntryChannelHandler
                        if (!alreadyWrapped) {
                            val proxy = Proxy.newProxyInstance(handler.classLoader, arrayOf(handler), EntryChannelHandler(delegate))
                            supplied = chain.args.toTypedArray().also { it[0] = proxy }
                            module.record(Log.INFO, ModuleMain.TAG, "ENTRY_BRIDGE_READY channel=ut")
                        }
                    } catch (error: Exception) {
                        failure("ENTRY_BRIDGE_WRAP_FAILED", error)
                    }
                }
                val arguments = supplied
                if (arguments == null) chain.proceed() else chain.proceed(arguments)
            }
            bridgeAvailable = true
        } catch (error: Exception) {
            bridgeAvailable = false
            failure("ENTRY_BRIDGE_UNAVAILABLE; Dart popup rules remain independent", error)
        }
    }

    private inner class EntryChannelHandler(private val delegate: Any) : InvocationHandler {
        override fun invoke(proxy: Any, method: Method, args: Array<out Any?>?): Any? {
            if (method.declaringClass == Any::class.java) return when (method.name) {
                "equals" -> args?.singleOrNull() === proxy
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> "PureQuark UT channel handler"
                else -> method.invoke(delegate, *(args ?: emptyArray()))
            }
            if (method.name == "onMethodCall" && args?.size == 2) {
                val call = args[0]
                val reply = args[1]
                if (call != null && reply != null && consumeEntryMessage(call, reply)) return null
            }
            try {
                return method.invoke(delegate, *(args ?: emptyArray()))
            } catch (error: InvocationTargetException) {
                throw error.targetException
            }
        }
    }

    private fun consumeEntryMessage(call: Any, reply: Any): Boolean {
        val arguments = callArguments.get(call) as? Map<*, *>
        PopupDiagnosticsHook.observeUt(callMethod.get(call), arguments)
        val ours = prepared?.entries?.contains(AotPlan.PERSONAL) == true &&
                callMethod.get(call) == "commitut" && arguments != null &&
                arguments["pageName"] == QuarkAotPatch.EVENT_PAGE &&
                arguments["comName"] == QuarkAotPatch.EVENT_MARKER &&
                (arguments["eventId"] as? Number)?.toInt() == 2101
        if (!ours) return false
        try {
            success.invoke(reply, true)
        } catch (error: Exception) {
            failure("ENTRY_REPLY_FAILED", error)
        }
        module.record(Log.INFO, ModuleMain.TAG, "MODULE_ENTRY_CLICK")
        mainHandler.post { openDialog() }
        return true
    }

    private fun entryAssetArguments(
        chain: XposedInterface.Chain,
        index: Int,
    ): Array<Any?>? {
        val candidate = prepared ?: return null
        return try {
            if (candidate.mappedLibraryPath() == null) {
                warn(
                    "ENTRY_ASSET_SKIPPED reason=no_matching_executable_mapping " +
                            "requested=${candidate.library.absolutePath}",
                )
                null
            } else {
                if (detailedLogging && !popupMappingReported) {
                    popupMappingReported = true
                    module.detail(
                        "POPUP_AOT_MAPPED rules=${candidate.popupPatches.applied.joinToString()}")
                }
                if (candidate.entries.isEmpty()) return null
                val original = chain.getArg(index) as AssetManager
                val replacement = assetManagers[original]
                    ?: QuarkAotPatch.withEntryAsset(original, candidate).also {
                        assetManagers[original] = it
                    }
                chain.args.toTypedArray().also { it[index] = replacement }
            }
        } catch (error: Throwable) {
            failure("ENTRY_ASSET_FAILED", error)
            null
        }
    }

    private fun openDialog() {
        try {
            val window = current.get()
            if (window == null || !window.isAttachedToWindow || !window.isShown) {
                warn("ENTRY_CLICK_IGNORED reason=no_active_entry_window")
                return
            }
            val activity = activityOf(window.context)
            if (activity == null || activity.isFinishing || activity.isDestroyed) {
                warn("ENTRY_CLICK_IGNORED reason=no_activity")
                return
            }
            ModuleSettingsDialog.show(activity, preview = false)
        } catch (error: Throwable) {
            failure("DIALOG_FAILED", error)
        }
    }

    private fun activityOf(context: Context): Activity? {
        var candidate = context
        repeat(16) {
            val activity = candidate as? Activity
            if (activity != null) return activity
            val next = (candidate as? ContextWrapper)?.baseContext ?: return null
            if (next === candidate) return null
            candidate = next
        }
        return null
    }

    private fun intercept(
        method: Method,
        id: String,
        action: (XposedInterface.Chain) -> Any?,
    ) {
        handles += module.hook(method)
            .setId("purequark.entry9.$id")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }

    private fun warn(message: String) {
        module.record(Log.WARN, ModuleMain.TAG, message)
    }

    private fun failure(message: String, error: Throwable) {
        module.record(Log.ERROR, ModuleMain.TAG, message, error)
    }

    private companion object {
        const val AOT_ARGUMENT = "--aot-shared-library-name="
        const val UT_CHANNEL = "com.quark.flutter/method/ut"
    }
}
