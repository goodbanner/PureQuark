package com.purequark.app.feature.device

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import com.purequark.app.config.ModuleSettings
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.lang.reflect.Method
import java.util.TreeMap

/**
 * Quark 10.22.5.1200: use the host's tablet branches and pad request identity
 * throughout its main process. Keep account parameters consistent before signing.
 * Settings are read once at startup; no display configuration or persistent host
 * tablet flags are rewritten.
 */
internal class TabletIdentityHook(
    private val module: ModuleMain,
    private val loader: ClassLoader,
) {
    private val accountSigning = ThreadLocal<Boolean>()
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private var configured = false
    @Volatile private var enabled = false

    fun install() {
        try {
            val booleanType = Boolean::class.javaPrimitiveType!!
            val largeScreen = Class.forName("yu3.f", false, loader)
            val tabletChecks = listOf(
                largeScreen.getDeclaredMethod("c"),
                largeScreen.getDeclaredMethod("d", Context::class.java),
            )
            check(tabletChecks.all { it.returnType == booleanType })
            val value = Class.forName("dv3.b", false, loader).getDeclaredMethod(
                "h", String::class.java, booleanType, booleanType,
            )
            val encode = Class.forName("kf1.c", false, loader).getDeclaredMethod(
                "h", TreeMap::class.java, String::class.java,
            )
            val provider = Class.forName("com.ucpro.feature.account.b1", false, loader)
                .getDeclaredMethod("d")
            check(value.returnType == String::class.java &&
                    encode.returnType == ByteArray::class.java &&
                    provider.returnType == HashMap::class.java)

            // Read settings before attachBaseContext can start host requests.
            // Application.attach is an intentional non-SDK LSPosed hook target.
            @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
            val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
            intercept(attach, "config") { chain ->
                val context = chain.getArg(0) as? Context
                if (context?.packageName == ModuleMain.HOST) configure(context)
                chain.proceed()
            }
            for (method in tabletChecks) {
                intercept(method, "is_pad_${method.name}") { chain ->
                    // Skip the host's cache writes when forcing tablet mode.
                    if (enabled) true else chain.proceed()
                }
            }
            intercept(value, "dt") { chain ->
                val original = chain.proceed()
                if ((accountSigning.get() ?: enabled) &&
                    (chain.getArg(0) as? String).equals("dt", ignoreCase = true) &&
                    (original == "phone" || original == "fold" || original == "pad")
                ) "pad" else original
            }
            intercept(encode, "account_sign") { chain ->
                val previous = accountSigning.get()
                accountSigning.set(enabled)
                try {
                    chain.proceed()
                } finally {
                    if (previous == null) accountSigning.remove() else accountSigning.set(previous)
                }
            }
            intercept(provider, "account_dt") { chain ->
                val original = chain.proceed()
                if (accountSigning.get() != true) original else {
                    // Copy only known phone identities before signing. Do not add
                    // missing fields, mutate the host map or retry the host call.
                    try {
                        val parameters = original as? HashMap<*, *>
                        val type = parameters?.get("dt")
                        if (parameters != null && (type == "phone" || type == "fold")) {
                            HashMap<Any?, Any?>(parameters).apply { put("dt", "pad") }
                        } else original
                    } catch (_: Throwable) {
                        original
                    }
                }
            }
        } catch (error: Throwable) {
            enabled = false
            configured = true
            handles.asReversed().forEach { handle -> runCatching { handle.unhook() } }
            handles.clear()
            throw error
        }
    }

    @Suppress("DEPRECATION")
    private fun configure(context: Context) {
        if (configured) return
        configured = true
        try {
            val version = context.packageManager.getPackageInfo(ModuleMain.HOST, 0).versionName
            enabled = version == SUPPORTED_VERSION && ModuleSettings.fromHost(context).snapshot().tabletIdentity
        } catch (error: Exception) {
            enabled = false
            module.log(Log.ERROR, ModuleMain.TAG, "TABLET_CONFIG_FAILED; identity unchanged", error)
        }
    }

    private fun intercept(method: Method, id: String, action: (XposedInterface.Chain) -> Any?) {
        method.isAccessible = true
        handles += module.hook(method)
            .setId("purequark.tablet.$id")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }

    private companion object {
        const val SUPPORTED_VERSION = "10.22.5.1200"
    }
}
