package com.purequark.app.feature.popup

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.util.Log
import androidx.core.net.toUri
import com.purequark.app.config.ModuleSettings
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import org.json.JSONObject
import java.lang.reflect.Method
import java.security.MessageDigest

/**
 * Opt-in observation, never an automatic marketing classifier.
 * Native CMS configurations and known Flutter exposure events are different stages:
 * neither a configuration nor a show attempt proves a dialog reached the screen.
 */
internal class PopupDiagnosticsHook(
    private val module: ModuleMain,
    private val loader: ClassLoader,
) {
    private var configured = false
    private val seen = linkedSetOf<String>()
    private val identifier = Regex("[A-Za-z0-9_.:-]{1,64}")
    private val flutterEvents = setOf(
        "operating_popup", "operating_popup_show", "operating_popup_close",
        "pop_88vipa", "pop_88vipa_cancel", "pop_88vipa_verify",
        "scanking_coupon_show", "scanking_coupon_click",
    )

    fun install() {
        @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
        val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java)
        module.hook(attach)
            .setId("purequark.popup.config")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                val context = chain.getArg(0) as? Context
                if (context?.packageName == ModuleMain.HOST && !configured) {
                    configured = true
                    try {
                        configure(context)
                    } catch (error: Exception) {
                        failure("config", error)
                    }
                }
                chain.proceed()
            }
    }

    @Suppress("DEPRECATION")
    private fun configure(context: Context) {
        if (!ModuleSettings.fromHost(context).snapshot().popupDiagnostics) return
        if (context.packageManager.getPackageInfo(ModuleMain.HOST, 0).versionName !=
            PopupRules.SUPPORTED_VERSION
        ) return
        installGroup("flutter", ::observeFlutter)
        installGroup("native_cms", ::observeNativeCms)
    }

    private fun observeFlutter(hooks: MutableList<XposedInterface.HookHandle>) {
        val call = Class.forName("io.flutter.plugin.common.MethodCall", false, loader)
        val reply = Class.forName($$"io.flutter.plugin.common.MethodChannel$Result", false, loader)
        val method = call.getField("method")
        val arguments = call.getField("arguments")
        val handler = Class.forName("po2.c", false, loader)
        observe(hooks, handler.getMethod("onMethodCall", call, reply), "flutter") { chain ->
            val value = chain.getArg(0)
            if (method.get(value) != "commitut") return@observe
            val data = arguments.get(value) as? Map<*, *> ?: return@observe
            val component = data["comName"] as? String ?: return@observe
            if (component !in flutterEvents) return@observe
            val event = (data["eventId"] as? Number)?.toInt()
            val params = data["params"] as? Map<*, *>
            // idType is the home marketing renderer discriminator; never dump params.
            val kind = (params?.get("idType") as? Number)?.toInt()
                ?: (params?.get("idType") as? String)?.toIntOrNull()
            record(listOf(
                "source=flutter stage=ut_event", "page=${code(data["pageName"])}",
                "component=$component", "event=$event", "idType=${kind ?: "none"}",
            ).joinToString(" "))
        }
    }

    private fun observeNativeCms(hooks: MutableList<XposedInterface.HookHandle>) {
        // MT: yr3.e.f consumes global_dialog CMS; yr3.e.m attempts SupernatantWindow.
        // f also handles no-show/error callbacks. Unknown biz/id/type combinations
        // are observed only: do not change `show`, skip f, or intercept all m calls.
        val owner = Class.forName("yr3.e", false, loader)
        val config = Class.forName("com.ucpro.feature.supernatant.MemberBizDialogConfig", false, loader)
        val extra = config.getField("extra")
        val id = config.getField("id")
        val type = config.getField("type")
        val show = config.getField("show")
        val url = config.getField("url")
        val receive = owner.getDeclaredMethod("f", owner, config)
        check(receive.returnType == Void.TYPE)
        observe(hooks, receive, "cms-config") { chain ->
            val value = chain.getArg(1) ?: return@observe
            val extraText = extra.get(value) as? String
            val data = if (extraText != null && extraText.length <= 16_384) {
                runCatching { JSONObject(extraText) }.getOrNull()
            } else null
            record(listOf(
                "source=native_cms stage=config", "id=${code(id.get(value))}",
                "type=${code(type.get(value))}", "show=${code(show.get(value))}",
                "biz=${code(data?.optString("biz_id"))}", "page=${code(data?.optString("page"))}",
                destination(url.get(value) as? String),
            ).joinToString(" "))
        }
        val attempt = owner.getDeclaredMethod("m", Any::class.java, Map::class.java)
        check(attempt.returnType == Void.TYPE)
        observe(hooks, attempt, "cms-show") { chain ->
            val data = chain.getArg(1) as? Map<*, *> ?: return@observe
            record(listOf(
                "source=native_cms stage=show_attempt", "type=${code(data["type"])}",
                "id=${code(data["dialog_id"])}", "biz=${code(data["biz_id"])}",
                "page=${code(data["page_name"])}",
            ).joinToString(" "))
        }
    }

    private fun installGroup(name: String, install: (MutableList<XposedInterface.HookHandle>) -> Unit) {
        val hooks = mutableListOf<XposedInterface.HookHandle>()
        try {
            install(hooks)
            module.log(Log.INFO, ModuleMain.TAG, "POPUP_DIAG_INSTALLED group=$name limit=80")
        } catch (error: Throwable) {
            hooks.asReversed().forEach { runCatching { it.unhook() } }
            failure(name, error)
        }
    }

    private fun observe(
        handles: MutableList<XposedInterface.HookHandle>,
        method: Method,
        id: String,
        inspect: (XposedInterface.Chain) -> Unit,
    ) {
        handles += module.hook(method)
            .setId("purequark.popup.observe.$id")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain ->
                try {
                    inspect(chain)
                } catch (_: Exception) {
                    // Observation must not change the original invocation or its exceptions.
                }
                chain.proceed()
            }
    }

    private fun record(event: String) {
        synchronized(seen) {
            if (seen.size >= 80 || !seen.add(event)) return
        }
        module.log(Log.INFO, ModuleMain.TAG, "POPUP_OBSERVED $event")
    }

    private fun code(value: Any?): String {
        val text = value as? String ?: return "none"
        return if (identifier.matches(text)) text else "other"
    }

    private fun destination(value: String?): String {
        if (value == null || value.length > 4096) return "host=none pathHash=none"
        val uri = value.toUri()
        val path = uri.path.orEmpty()
        val hash = MessageDigest.getInstance("SHA-256").digest(path.toByteArray(Charsets.UTF_8))
            .take(6).joinToString("") { "%02x".format(it.toInt() and 0xff) }
        // Never log URL queries, fragments, raw paths, extra payloads, titles or account data.
        return "host=${code(uri.host)} pathHash=$hash"
    }

    private fun failure(group: String, error: Throwable) {
        module.log(Log.WARN, ModuleMain.TAG,
            "POPUP_DIAG_FAILED group=$group type=${error.javaClass.simpleName}")
    }
}
