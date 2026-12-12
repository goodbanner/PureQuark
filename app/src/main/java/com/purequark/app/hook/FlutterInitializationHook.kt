package com.purequark.app.hook

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.util.Log
import com.purequark.app.debug.StartupPerformance
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.InvocationTargetException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/** Defer only the verified asynchronous loader API. Never retain an interception Chain. */
internal class FlutterInitializationHook(
    private val module: ModuleMain,
    private val loader: ClassLoader,
    private val vmInitialized: () -> Boolean,
    private val prepare: (Context) -> QuarkAotPatch.Prepared,
) {
    private val main = Handler(Looper.getMainLooper())
    private val pending = ArrayDeque<Runnable>() // Main thread only; keep every original callback.
    @Volatile private var preparation: CompletableFuture<QuarkAotPatch.Prepared>? = null

    fun install(): List<XposedInterface.HookHandle> {
        val handles = mutableListOf<XposedInterface.HookHandle>()
        try {
            val type = Class.forName("io.flutter.embedding.engine.loader.FlutterLoader", false, loader)
            val settings = Class.forName($$"$${type.name}$Settings", false, loader)
            val settingsField = type.declaredFields.single { it.type == settings }.apply { isAccessible = true }
            val initialized = type.getMethod("initialized")
            check(initialized.returnType == Boolean::class.javaPrimitiveType)
            val async = type.getMethod("ensureInitializationCompleteAsync", Context::class.java,
                Array<String>::class.java, Handler::class.java, Runnable::class.java)
            check(async.returnType == Void.TYPE)
            val invoker = module.getInvoker(async)
            handles += module.hook(async).setId("purequark.flutter.async_prepare")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val receiver = chain.thisObject
                    val context = chain.getArg(0) as? Context
                    if (Looper.myLooper() != Looper.getMainLooper() || receiver == null || context == null ||
                        chain.getArg(2) !is Handler || chain.getArg(3) !is Runnable || vmInitialized() ||
                        settingsField.get(receiver) == null || initialized.invoke(receiver) == true
                    ) return@intercept chain.proceed()
                    val ready = start(context)
                    if (ready.isDone) return@intercept chain.proceed()
                    val arguments = chain.args.toTypedArray()
                    arguments[1] = (arguments[1] as? Array<*>)?.copyOf()
                    pending += Runnable {
                        try { invoker.invoke(receiver, *arguments) }
                        catch (error: InvocationTargetException) { throw error.targetException }
                    }
                    try { module.detail("AOT_ASYNC_DEFERRED pending=${pending.size}") }
                    catch (_: Exception) { /* A log failure must not replay an owned request twice. */ }
                    null
                }
            val begin = type.getMethod("startInitialization", Context::class.java, settings)
            handles += module.hook(begin).setId("purequark.flutter.prepare_early")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept { chain ->
                    val result = chain.proceed()
                    val context = chain.getArg(0) as? Context
                    if (context != null && !vmInitialized()) {
                        runCatching { start(context) }.onFailure {
                            module.record(Log.WARN, ModuleMain.TAG, "AOT_PREFETCH_FAILED", it)
                        }
                    }
                    result
                }
            module.detail("AOT_ASYNC_INSTALLED revision=1")
            return handles
        } catch (error: Throwable) {
            for (handle in handles.asReversed()) {
                try { handle.unhook() } catch (_: Throwable) { /* Continue rollback. */ }
            }
            module.record(Log.WARN, ModuleMain.TAG, "AOT_ASYNC_UNAVAILABLE; synchronous path retained", error)
            return emptyList()
        }
    }

    @Synchronized private fun start(context: Context): CompletableFuture<QuarkAotPatch.Prepared> {
        preparation?.let { return it }
        val app = context.applicationContext ?: context
        val ready = CompletableFuture<QuarkAotPatch.Prepared>()
        preparation = ready
        preparing = true
        ready.whenComplete { _, error ->
            main.post {
                val requests = pending.toList()
                pending.clear()
                try { module.detail("AOT_ASYNC_READY success=${error == null} pending=${requests.size}") }
                catch (_: Exception) { /* Continue the original requests even if diagnostics fail. */ }
                requests.forEach { main.post(it) }
            }
        }
        try {
            Thread({
                try { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                catch (_: Exception) { /* Priority does not determine correctness. */ }
                try { ready.complete(prepare(app)) }
                catch (error: Throwable) { ready.completeExceptionally(error) }
                finally { preparing = false }
            }, "PureQuark-AotPrepare").apply { isDaemon = true }.start()
        } catch (error: Throwable) {
            preparing = false
            ready.completeExceptionally(error)
        }
        return ready
    }

    fun prepared(context: Context): QuarkAotPatch.Prepared {
        val ready = start(context)
        // A truly synchronous caller requires initialization before returning. Bound this fallback;
        // the intercepted async path resumes only after ready and never waits here.
        if (!ready.isDone) module.record(Log.WARN, ModuleMain.TAG, "AOT_SYNC_FALLBACK pending=true")
        return StartupPerformance.measure(module, "aot.ready") { ready.get(8, TimeUnit.SECONDS) }
    }

    companion object {
        @Volatile var preparing = false
            private set
    }
}
