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
import com.purequark.app.ui.settings.ModuleSettingsDialog
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.IdentityHashMap

/**
 * Version-pinned Dart entry adapter, using only libxposed API 102 hooks.
 * No semantics forcing, hit rectangles, touch interception or generic pop hook.
 * QuarkAotPatch and DriveEntryPatch record the Dart control/callback evidence.
 */
internal class EntryHook(
    private val module: ModuleMain,
    loader: ClassLoader,
) {
    private val windowClass =
        Class.forName("com.ucpro.feature.flutter.FlutterAppWindow", false, loader)
    private val jniClass =
        Class.forName("io.flutter.embedding.engine.FlutterJNI", false, loader)
    private val callClass = Class.forName("io.flutter.plugin.common.MethodCall", false, loader)
    private val resultClass =
        Class.forName($$"io.flutter.plugin.common.MethodChannel$Result", false, loader)
    private val utClass = Class.forName("po2.c", false, loader)
    private val callMethod = callClass.getField("method")
    private val callArguments = callClass.getField("arguments")
    private val success = resultClass.getMethod("success", Any::class.java)
    private val initCalled = jniClass.getDeclaredField("initCalled").apply { isAccessible = true }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val assetManagers = IdentityHashMap<AssetManager, AssetManager>()
    private var current = WeakReference<View>(null)
    @Volatile private var prepared: QuarkAotPatch.Prepared? = null
    private var popupDiagnostics = false
    private var popupMappingReported = false

    fun install() {
        try {
            for (name in listOf("onResume", "onPause", "onDestroy")) {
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
            // This exact class handles com.quark.flutter/method/ut, verified in MT.
            // The patched close callback uses an existing spm string as a distinct
            // component. Consume it here before the host's analytics handler.
            intercept(
                utClass.getMethod("onMethodCall", callClass, resultClass), "entry-message",
            ) { chain ->
                val call = chain.getArg(0)
                val arguments = callArguments.get(call) as? Map<*, *>
                val ours = prepared != null && callMethod.get(call) == "commitut" &&
                        arguments != null && arguments["pageName"] == QuarkAotPatch.EVENT_PAGE &&
                        arguments["comName"] == QuarkAotPatch.EVENT_MARKER &&
                        (arguments["eventId"] as? Number)?.toInt() == 2101
                if (!ours) {
                    chain.proceed()
                } else {
                    // Match the host's normal success reply without forwarding the event.
                    try {
                        success.invoke(chain.getArg(1), true)
                    } catch (error: Throwable) {
                        failure("ENTRY_REPLY_FAILED", error)
                    }
                    mainHandler.post { openDialog() }
                    null
                }
            }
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
                        val startupSettings = try {
                            ModuleSettings.fromHost(context).snapshot()
                        } catch (error: RuntimeException) {
                            failure("SETTINGS_READ_FAILED; popup blocking disabled", error)
                            ModuleSettings.Snapshot()
                        }
                        val candidate = QuarkAotPatch.prepare(
                            context, module.moduleApplicationInfo, startupSettings,
                        )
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
                        popupDiagnostics = startupSettings.popupDiagnostics
                        val patches = candidate.popupPatches
                        if (patches.rejected.isNotEmpty()) {
                            warn("POPUP_PATCH_REJECTED rules=${patches.rejected.joinToString()}; entry preserved")
                        }
                        if (popupDiagnostics) {
                            val rules = patches.applied.joinToString()
                            module.log(Log.INFO, ModuleMain.TAG,
                                "POPUP_AOT_PREPARED rules=$rules master=${startupSettings.popupBlocking}")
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
                if (popupDiagnostics && !popupMappingReported) {
                    popupMappingReported = true
                    module.log(Log.INFO, ModuleMain.TAG,
                        "POPUP_AOT_MAPPED rules=${candidate.popupPatches.applied.joinToString()}")
                }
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
        module.log(Log.WARN, ModuleMain.TAG, message)
    }

    private fun failure(message: String, error: Throwable) {
        module.log(Log.ERROR, ModuleMain.TAG, message, error)
    }

    private companion object {
        const val AOT_ARGUMENT = "--aot-shared-library-name="
    }
}
