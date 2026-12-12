package com.purequark.app.feature.download

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.purequark.app.compat.DexLocator
import com.purequark.app.compat.DownloadTargets
import com.purequark.app.config.ModuleSettings
import com.purequark.app.debug.ModuleLog
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.download.DownloadAssistDialog
import io.github.libxposed.api.XposedInterface
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/** Native JSAPI boundary only: Quark owns the button, selection and request building. */
internal class DownloadEnhanceHook(private val module: ModuleMain, private val loader: ClassLoader) {
    private val main = Handler(Looper.getMainLooper())
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    @Volatile private var current = WeakReference<Activity>(null)
    private val forwarding = ThreadLocal<Any>()
    private val busy = AtomicBoolean()
    private var installed = false

    @Synchronized fun install(context: Context) {
        if (installed) return
        try {
            installHooks(context)
        } catch (error: Throwable) {
            for (handle in handles.asReversed()) {
                try { handle.unhook() } catch (_: Throwable) { /* Continue rollback. */ }
            }
            handles.clear()
            throw error
        }
    }

    private fun installHooks(context: Context) {
        val app = context.applicationContext
        val settings = ModuleSettings.fromHost(app)
        if (!settings.snapshot().downloadEnhance) return
        val targets = DownloadTargets.resolve(DexLocator.get(app, loader, module))
        if (context is Activity) current = WeakReference(context)
        val source = QuarkDownloadSource(app, targets)
        val transfer = DownloadTransfer(source)
        // A new invocation preserves other modules' hooks. Our identity guard below
        // skips only this chooser; no completed Chain is retained or reused.
        val nativeInvoker = module.getInvoker(targets.dispatch)
        val resultClass = Class.forName("com.uc.base.jssdk.JSApiResult", false, loader)
        val statusClass = Class.forName($$"com.uc.base.jssdk.JSApiResult$JsResultStatus", false, loader)
        val constructor = resultClass.getConstructor(statusClass, JSONObject::class.java)
        val callbackType = Class.forName(DownloadTargets.CALLBACK, false, loader)
        val callback = callbackType.getMethod("onExecuted", resultClass)
        val ok = statusClass.getField("OK").get(null)
        val failed = statusClass.getField("UNKNOWN_ERROR").get(null)

        fun reply(receiver: Any, success: Boolean) {
            try {
                val data = JSONObject().put("data", JSONArray()).put("record_ids", JSONArray())
                callback.invoke(receiver, constructor.newInstance(if (success) ok else failed, data))
            } catch (_: Exception) { event("CALLBACK_FAILED") }
        }

        hook(Instrumentation::class.java.getDeclaredMethod("callActivityOnResume", Activity::class.java)) { chain ->
            val result = chain.proceed()
            val activity = chain.getArg(0) as Activity
            if (activity.packageName == ModuleMain.HOST) current = WeakReference(activity)
            result
        }
        hook(Instrumentation::class.java.getDeclaredMethod("callActivityOnPause", Activity::class.java)) { chain ->
            val result = chain.proceed()
            if (current.get() === chain.getArg(0)) current.clear()
            result
        }
        val statusCode = targets.decode.parameterTypes.single().getMethod("statusCode")
        hook(targets.decode) { chain ->
            val result = chain.proceed()
            try { source.observeResponse(statusCode.invoke(chain.getArg(0)) as Int, result as? String) }
            catch (_: Exception) { /* Unverified responses are rejected by the source. */ }
            result
        }
        hook(targets.dispatch) { chain ->
            if (chain.getArg(0) != CREATE || !settings.snapshot().downloadEnhance) return@hook chain.proceed()
            val resolver = chain.thisObject ?: return@hook chain.proceed()
            val raw = chain.getArg(1) as? JSONObject ?: return@hook chain.proceed()
            if (forwarding.get() === resolver) return@hook chain.proceed()
            val receiver = chain.getArg(2) ?: return@hook chain.proceed()
            if (current.get() == null || raw.optJSONArray("data")?.length()?.let { it > 0 } != true) return@hook chain.proceed()
            val payload = try {
                val text = raw.toString()
                if (text.length > 1024 * 1024) return@hook chain.proceed()
                JSONObject(text)
            } catch (_: Exception) { return@hook chain.proceed() }
            if (!busy.compareAndSet(false, true)) {
                main.post { toast("已有下载转交正在处理"); reply(receiver, false) }
                return@hook true
            }
            lateinit var request: DownloadRequest
            request = DownloadRequest(forward = {
                val nativeCallback = Proxy.newProxyInstance(callbackType.classLoader, arrayOf(callbackType)) { proxy, method, args ->
                    when {
                        method.declaringClass == Any::class.java -> when (method.name) {
                            "equals" -> args?.singleOrNull() === proxy
                            "hashCode" -> System.identityHashCode(proxy)
                            "toString" -> "PureQuark download callback"
                            else -> null
                        }
                        method == callback -> {
                            request.nativeReply { callback.invoke(receiver, args?.singleOrNull()) }
                            null
                        }
                        else -> method.invoke(receiver, *(args ?: emptyArray()))
                    }
                }
                forwarding.set(resolver)
                try {
                    check(nativeInvoker.invoke(resolver, CREATE, payload, nativeCallback) == true)
                    event("NATIVE_DISPATCHED")
                } finally { forwarding.remove() }
            }, reply = { reply(receiver, it) }, release = { busy.set(false) })
            event("REQUEST items=${payload.getJSONArray("data").length()}")
            main.post {
                fun finish(success: Boolean, state: String, message: String, count: Int = 0) {
                    if (!request.finish(success)) return
                    if (message.isNotEmpty()) toast(message)
                    event("RESULT state=$state count=$count")
                }
                fun native() {
                    try { request.forwardNative() }
                    catch (error: Exception) {
                        event("NATIVE_FAILED type=${error.javaClass.simpleName}")
                        toast("夸克下载调用失败，请重试")
                    }
                }
                val activity = current.get()?.takeUnless { it.isFinishing || it.isDestroyed || !it.hasWindowFocus() }
                if (activity == null || !settings.snapshot().downloadEnhance) {
                    native()
                    return@post
                }
                try {
                    DownloadAssistDialog.choose(activity, payload.getJSONArray("data").length(), { destination ->
                        event("DESTINATION value=$destination")
                        if (destination == DownloadAssistDialog.Destination.NATIVE) {
                            native()
                        } else if (request.beginExternal()) {
                            try {
                                val files = DownloadSelection.files(payload)
                                event("SELECTION files=${files.size} foldersSkipped=${payload.getJSONArray("data").length() - files.size}")
                                transfer.start(activity, resolver, files, payload.optString("session_id"), destination, ::finish)
                            } catch (error: IllegalArgumentException) {
                                finish(false, "invalid_selection", error.message ?: "所选文件信息无效")
                            } catch (_: Exception) {
                                finish(false, "transfer_failed", "无法打开下载助手")
                            }
                        }
                    }, {
                        if (request.cancel()) event("RESULT state=cancelled count=0")
                    })
                    event("DIALOG_SHOWN")
                } catch (error: Exception) {
                    event("DIALOG_FAILED type=${error.javaClass.simpleName}")
                    finish(false, "dialog_failed", "无法打开下载助手")
                }
            }
            true
        }
        installed = true
        event("INSTALLED revision=2 mode=native_button aot=false")
    }

    private fun toast(message: String) {
        current.get()?.takeUnless { it.isFinishing || it.isDestroyed }?.let {
            Toast.makeText(it, message, Toast.LENGTH_LONG).show()
        }
    }

    private fun event(detail: String) {
        val message = "DOWNLOAD_ENHANCE_$detail"
        module.detail(message)
        if (ModuleLog.detailed) Log.d(ModuleMain.TAG, message)
    }

    private fun hook(method: Method, action: (XposedInterface.Chain) -> Any?) {
        method.isAccessible = true
        handles += module.hook(method).setId("purequark.download.enhance.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { action(it) }
    }

    private companion object {
        const val CREATE = "clouddrive.createDownload"
    }
}
