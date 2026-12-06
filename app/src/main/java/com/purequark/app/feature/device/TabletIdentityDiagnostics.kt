package com.purequark.app.feature.device

import android.util.JsonReader
import android.util.JsonToken
import android.util.Log
import androidx.core.net.toUri
import com.purequark.app.hook.ModuleMain
import io.github.libxposed.api.XposedInterface
import java.io.StringReader
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.URLDecoder
import java.util.Collections
import java.util.TreeMap
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicInteger

/** Read-only diagnostics for Quark 10.22.5.1200. No request or response is rewritten. */
internal class TabletIdentityDiagnostics(
    private val module: ModuleMain,
    private val loader: ClassLoader,
) {
    private class NetworkTrace(val id: Int, val endpoint: String, val dt: String) {
        val bodyLayers = mutableSetOf<String>()
    }

    private data class AccountTrace(val id: Int, val operation: String)

    private val networkIds = AtomicInteger()
    private val accountIds = AtomicInteger()
    private val playLogs = AtomicInteger()
    private val diagnosticErrors = AtomicInteger()
    private val requests = Collections.synchronizedMap(WeakHashMap<Any, NetworkTrace>())
    private val responses = Collections.synchronizedMap(WeakHashMap<Any, NetworkTrace>())
    private val bodies = Collections.synchronizedMap(WeakHashMap<ByteArray, NetworkTrace>())
    private val accountScope = ThreadLocal<AccountTrace>()
    private val callbackHooks = mutableMapOf<Method, XposedInterface.HookHandle>()
    private val handles = mutableListOf<XposedInterface.HookHandle>()

    fun install(identityEnabled: Boolean, popupBlockRequested: Boolean) {
        emit(
            "TABLET_DIAG_CONFIG revision=3 identityEnabled=$identityEnabled " +
                    "popupBlockRequested=$popupBlockRequested networkLimit=$NETWORK_LIMIT accountLimit=$ACCOUNT_LIMIT",
        )
        // Failures in one observation group must not disable the identity experiment.
        installGroup("account") { installAccount(it) }
        installGroup("network") { installNetwork(it) }
        installGroup("sync_network") { installSyncNetwork(it) }
        installGroup("play_callback") { group ->
            // MT: ll3.l.y -> anthology.a.k -> n.p0 (file/v2/play).
            // This is an independent fallback, not a claim that all players use it.
            val callback = hostClass($$"ll3.l$a")
            hook(callback.getDeclaredMethod("onResponse", String::class.java), group) { chain ->
                observe("play_response") {
                    if (playLogs.incrementAndGet() <= 20) {
                        emit(
                            "TABLET_PLAY_RESULT source=anthology path=/1/clouddrive/file/v2/play " +
                                    businessFields(chain.getArg(0) as? String),
                        )
                    }
                }
                chain.proceed()
            }
            val failure = callback.getDeclaredMethod(
                "onError", Int::class.javaPrimitiveType!!, String::class.java,
            )
            hook(failure, group) { chain ->
                observe("play_failure") {
                    if (playLogs.incrementAndGet() <= 20) {
                        emit("TABLET_PLAY_FAILURE source=anthology callbackCode=${chain.getArg(0) as? Int}")
                    }
                }
                chain.proceed()
            }
        }
        installGroup("drive_decode") { group ->
            val helper = hostClass("com.ucpro.feature.clouddrive.CloudDriveHelper")
            val decode = helper.getDeclaredMethod("h", ByteArray::class.java, Int::class.javaPrimitiveType!!,
                Boolean::class.javaPrimitiveType!!)
            hook(decode, group) { chain ->
                val result = chain.proceed()
                observe("drive_decode") {
                    val bytes = chain.getArg(0) as? ByteArray
                    val trace = bytes?.let { bodies[it] }
                    if (trace != null) reportBody(trace, "drive_decoded", result as? String)
                }
                result
            }
            // P consumes the synchronous stream itself, then returns decoded text.
            // Observe its return value; never call it or read its stream ourselves.
            val syncDecode = helper.getDeclaredMethod("P", hostClass("com.uc.base.net.unet.HttpResponse"))
            hook(syncDecode, group) { chain ->
                val result = chain.proceed()
                observe("drive_sync_decode") {
                    responses[chain.getArg(0)]?.let { trace ->
                        reportBody(trace, "drive_sync_decoded", result as? String)
                    }
                }
                result
            }
        }
    }

    private fun installAccount(group: MutableList<XposedInterface.HookHandle>) {
        val account = hostClass("kf1.c")
        val response = hostClass("com.uc.base.account.service.account.net.UCAccountResponse")
        val send = account.getDeclaredMethod("e", TreeMap::class.java)
        val encode = account.getDeclaredMethod("h", TreeMap::class.java, String::class.java)
        val httpStatus = response.getField("respCode")
        val jsonContent = response.getField("jsonContent")

        // The identity hook reports the provider value it actually returns.
        // Observing that method here would depend on hook ordering. This signed
        // body observation is the authoritative check after all provider hooks.
        hook(encode, group) { chain ->
            val result = chain.proceed()
            observe("account_body") {
                accountScope.get()?.let { scope ->
                    emit(
                        "TABLET_ACCOUNT_BODY aid=${scope.id} stage=signed_before_encrypt " +
                                "clientInfoDt=${bodyDeviceType(result as? ByteArray)}",
                    )
                }
            }
            result
        }
        hook(send, group) { chain ->
            val previous = accountScope.get()
            val scope = observe("account_start") {
                val id = accountIds.incrementAndGet()
                if (id == ACCOUNT_LIMIT + 1) emit("TABLET_DIAG_LIMIT group=account limit=$ACCOUNT_LIMIT")
                if (id > ACCOUNT_LIMIT) null else {
                    val operation = operationLabel((chain.getArg(0) as? Map<*, *>)?.get("method"))
                    emit("TABLET_ACCOUNT_BEGIN aid=$id operation=$operation")
                    AccountTrace(id, operation)
                }
            }
            // A nested, unobserved request must not inherit its parent's correlation id.
            if (scope == null) accountScope.remove() else accountScope.set(scope)
            try {
                val result = chain.proceed()
                if (scope != null) observe("account_result") {
                    val status = if (result == null) "missing" else httpStatus.getInt(result).toString()
                    val json = if (result == null) null else jsonContent.get(result) as? String
                    emit(
                        "TABLET_ACCOUNT_RESULT aid=${scope.id} operation=${scope.operation} " +
                                "http=$status ${businessFields(json)}",
                    )
                }
                result
            } catch (error: Throwable) {
                if (scope != null) observe("account_throw") {
                    emit("TABLET_ACCOUNT_THROW aid=${scope.id} type=${error.javaClass.name}")
                }
                throw error
            } finally {
                if (previous == null) accountScope.remove() else accountScope.set(previous)
            }
        }
    }

    private fun installNetwork(group: MutableList<XposedInterface.HookHandle>) {
        val requestClass = hostClass("com.uc.base.net.unet.HttpRequest")
        val infoClass = hostClass("com.uc.base.net.unet.HttpRequestInfo")
        val responseClass = hostClass("com.uc.base.net.unet.HttpResponse")
        val callbackClass = hostClass("com.uc.base.net.unet.HttpCallback")
        val errorClass = hostClass("com.uc.base.net.unet.HttpException")
        val requestInfo = requestClass.getDeclaredMethod("requestInfo")
        val urlString = infoClass.getDeclaredMethod("urlString")
        val httpStatus = responseClass.getDeclaredMethod("statusCode")
        val wasCached = responseClass.getDeclaredMethod("wasCached")
        val networkError = errorClass.getDeclaredMethod("errorCode")
        val setCallback = requestClass.getDeclaredMethod("setCallback", callbackClass)
        val getCallback = requestClass.getDeclaredMethod("callback")
        val build = hostClass($$"com.uc.base.net.unet.HttpRequest$Builder").getDeclaredMethod("build")
        val bodyClass = hostClass("com.uc.base.net.unet.HttpResponseBody")
        // MT: Kotlin bridge convertFromUcResponse reads responseBody().data(),
        // bypassing HttpResponse.data(). These fields hold completed async bytes.
        val responseBody = responseClass.getDeclaredField("mBody").apply { isAccessible = true }
        val bodyData = bodyClass.getDeclaredField("mData").apply { isAccessible = true }
        val bodyLength = bodyClass.getDeclaredField("mLength").apply { isAccessible = true }

        // Observe only values the host already reads. Calling data()/string() ourselves
        // could consume a synchronous response stream, so never do that here.
        for (name in listOf("data", "string")) {
            hook(responseClass.getDeclaredMethod(name), group) { chain ->
                val result = chain.proceed()
                observe("response_value") {
                    responses[chain.thisObject]?.let { trace ->
                        when (result) {
                            is ByteArray -> {
                                reportBytes(trace, result, result.size)
                            }
                            is String -> reportBody(trace, "raw", result)
                            else -> Unit
                        }
                    }
                }
                result
            }
        }

        fun register(candidate: Any?, registeredCallback: Any?) {
            observe("callback_registration") registration@ {
                val request = candidate ?: return@registration
                val callback = registeredCallback ?: return@registration
                val info = requestInfo.invoke(request) ?: return@registration
                val url = urlString.invoke(info) as? String ?: return@registration
                trackRequest(request, url, "callback_registered", callback.javaClass.name)
                    ?: return@registration

                // Resolve actual implementations, including inherited ones. Do not
                // replace HttpCallback objects or hook abstract interface methods.
                val body = callback.javaClass.getMethod("onBodyReceived", requestClass, responseClass)
                val failure = callback.javaClass.getMethod("onFailure", requestClass, errorClass)
                val cancel = callback.javaClass.getMethod("onCancel", requestClass)
                installCallback(body) { call ->
                    val trace = observe("http_response") response@ {
                        val current = requests[call.getArg(0)] ?: return@response null
                        val value = call.getArg(1) ?: return@response null
                        responses[value] = current
                        emit(
                            "TABLET_HTTP_RESULT nid=${current.id} ${current.endpoint} " +
                                    "registeredDt=${current.dt} http=${httpStatus.invoke(value)} " +
                                    "cached=${wasCached.invoke(value)}",
                        )
                        observe("buffered_response") buffered@ {
                            val buffer = responseBody.get(value) ?: return@buffered
                            val bytes = bodyData.get(buffer) as? ByteArray ?: return@buffered
                            reportBytes(current, bytes, bodyLength.getInt(buffer))
                        }
                        current
                    }
                    try {
                        call.proceed()
                    } finally {
                        observe("callback_end") {
                            if (trace != null && synchronized(trace) { trace.bodyLayers.isEmpty() }) {
                                emit("TABLET_BODY_PENDING nid=${trace.id} stage=callback_return")
                            }
                        }
                    }
                }
                installCallback(failure) { call ->
                    observe("network_failure") failure@ {
                        val current = requests[call.getArg(0)] ?: return@failure
                        val error = call.getArg(1)
                        val code = if (error == null) "missing" else networkError.invoke(error)
                        emit("TABLET_NET_FAILURE nid=${current.id} ${current.endpoint} netCode=$code")
                    }
                    call.proceed()
                }
                installCallback(cancel) { call ->
                    observe("network_cancel") {
                        requests[call.getArg(0)]?.let {
                            emit("TABLET_NET_CANCEL nid=${it.id} ${it.endpoint}")
                        }
                    }
                    call.proceed()
                }
            }
        }
        hook(setCallback, group) { chain ->
            val result = chain.proceed()
            register(chain.thisObject, chain.getArg(0))
            result
        }
        // Builder.build is a second entry if ART has inlined the small setter.
        // Registration is deduplicated by request object and callback Method.
        hook(build, group) { chain ->
            val result = chain.proceed()
            observe("builder_result") {
                if (result != null) register(result, getCallback.invoke(result))
            }
            result
        }
    }

    private fun installSyncNetwork(group: MutableList<XposedInterface.HookHandle>) {
        // MT: wh2.q.e (identity/get) and mg2.u.u (file/sort) call Builder.execute.
        // These synchronous requests have no HttpCallback to register.
        val builder = hostClass($$"com.uc.base.net.unet.HttpRequest$Builder")
        val requestField = builder.getDeclaredField("mRequest").apply { isAccessible = true }
        val requestInfo = hostClass("com.uc.base.net.unet.HttpRequest").getDeclaredMethod("requestInfo")
        val urlString = hostClass("com.uc.base.net.unet.HttpRequestInfo").getDeclaredMethod("urlString")
        val responseClass = hostClass("com.uc.base.net.unet.HttpResponse")
        val httpStatus = responseClass.getDeclaredMethod("statusCode")
        val wasCached = responseClass.getDeclaredMethod("wasCached")
        val getError = responseClass.getDeclaredMethod("error")
        val errorCode = hostClass("com.uc.base.net.unet.HttpException").getDeclaredMethod("errorCode")

        hook(builder.getDeclaredMethod("execute"), group) { chain ->
            val result = chain.proceed()
            observe("sync_response") response@ {
                val request = requestField.get(chain.thisObject) ?: return@response
                val info = requestInfo.invoke(request) ?: return@response
                val url = urlString.invoke(info) as? String ?: return@response
                val trace = trackRequest(request, url, "sync_return", "none") ?: return@response
                if (result == null) {
                    emit("TABLET_SYNC_RESULT_MISSING nid=${trace.id} ${trace.endpoint}")
                    return@response
                }
                responses[result] = trace
                val error = getError.invoke(result)
                val code = if (error == null) "missing" else errorCode.invoke(error)
                emit(
                    "TABLET_HTTP_RESULT nid=${trace.id} source=sync ${trace.endpoint} " +
                            "registeredDt=${trace.dt} http=${httpStatus.invoke(result)} " +
                            "cached=${wasCached.invoke(result)} netCode=$code",
                )
            }
            result
        }
    }

    private fun trackRequest(request: Any, url: String, stage: String, callback: String): NetworkTrace? {
        val endpoint = endpoint(url) ?: return null
        return synchronized(requests) {
            requests[request] ?: run {
                val id = networkIds.incrementAndGet()
                if (id == NETWORK_LIMIT + 1) {
                    emit("TABLET_DIAG_LIMIT group=network limit=$NETWORK_LIMIT")
                }
                if (id > NETWORK_LIMIT) null else {
                    NetworkTrace(id, endpoint, urlDeviceType(url)).also {
                        requests[request] = it
                        emit("TABLET_NET_REQUEST nid=$id stage=$stage $endpoint dt=${it.dt} callback=$callback")
                    }
                }
            }
        }
    }

    private fun installCallback(method: Method, action: (XposedInterface.Chain) -> Any?) {
        synchronized(callbackHooks) {
            if (method in callbackHooks) return
            check(!Modifier.isAbstract(method.modifiers))
            callbackHooks[method] = bind(method, action)
        }
    }

    private fun reportBody(trace: NetworkTrace, layer: String, body: String?) {
        if (!synchronized(trace) { trace.bodyLayers.add(layer) }) return
        emit("TABLET_BUSINESS_RESULT nid=${trace.id} layer=$layer ${trace.endpoint} ${businessFields(body)}")
    }

    private fun reportBytes(trace: NetworkTrace, bytes: ByteArray, length: Int) {
        check(length in 0..bytes.size)
        bodies[bytes] = trace
        if (length <= MAX_BODY_CHARS) {
            reportBody(trace, "raw", String(bytes, 0, length, Charsets.UTF_8))
        } else reportBodyTooLarge(trace)
    }

    private fun reportBodyTooLarge(trace: NetworkTrace) {
        if (!synchronized(trace) { trace.bodyLayers.add("raw") }) return
        emit("TABLET_BUSINESS_RESULT nid=${trace.id} layer=raw ${trace.endpoint} format=too_large")
    }

    private fun installGroup(name: String, install: (MutableList<XposedInterface.HookHandle>) -> Unit) {
        val group = mutableListOf<XposedInterface.HookHandle>()
        try {
            install(group)
            handles += group
            emit("TABLET_DIAG_INSTALLED group=$name")
        } catch (error: Throwable) {
            group.asReversed().forEach { runCatching { it.unhook() } }
            emit("TABLET_DIAG_INSTALL_FAILED group=$name type=${error.javaClass.name}")
        }
    }

    private fun hook(
        method: Method,
        group: MutableList<XposedInterface.HookHandle>,
        action: (XposedInterface.Chain) -> Any?,
    ) {
        group += bind(method, action)
    }

    private fun bind(method: Method, action: (XposedInterface.Chain) -> Any?): XposedInterface.HookHandle {
        method.isAccessible = true
        return module.hook(method)
            .setId("purequark.tablet.diag3.${method.declaringClass.name}.${method.name}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }

    private fun hostClass(name: String): Class<*> = Class.forName(name, false, loader)

    private inline fun <T> observe(stage: String, action: () -> T): T? = try {
        action()
    } catch (error: Throwable) {
        if (diagnosticErrors.incrementAndGet() <= 5) {
            emit("TABLET_DIAG_ERROR stage=$stage type=${error.javaClass.name}")
        }
        null
    }

    private fun emit(message: String) {
        module.log(Log.INFO, ModuleMain.TAG, message)
    }

    companion object {
        private const val NETWORK_LIMIT = 120
        private const val ACCOUNT_LIMIT = 30
        private const val MAX_BODY_CHARS = 524288
        private val API_HOSTS = setOf("drive-m.quark.cn", "drive-gray.quark.cn")
        private val NUMERIC = Regex("-?[0-9]{1,12}")
        private val OPERATION = Regex("[A-Za-z][A-Za-z0-9_.]{0,79}")
        private val BUSINESS_KEYS = setOf("code", "status", "errno")
        // Exact static paths found in this APK via MT, without query parameters.
        // Unknown/dynamic paths are redacted, not guessed from character patterns.
        private val KNOWN_PATHS = setOf(
            "act/tb_aac/command", "act/tb_aac/render", "activ/manage/coupon/available",
            "activ/manage/coupon/usable", "activ/right/list", "activ/right/receive",
            "apkfile/judge", "auth/identity/get", "backup/judge",
            "backup/path/judge", "backup/setting", "backup/task/sync",
            "batch/get/video/trans/resolution/list", "behavior/event/report", "chat/conv/config",
            "chat/conv/create", "chat/conv/list", "chat/conv/meta",
            "chat/conv/msg/batch_send", "chat/conv/msg/send", "chat/conv/pop_msg/query_read",
            "chat/conv/share/token", "customize_setting", "customize_setting/change",
            "devices/abnormal_list", "devices/device_info", "download/list",
            "file/appeal", "file/current/list", "file/download",
            "file/info", "file/info/list", "file/info/v2",
            "file/play/project", "file/risk_type", "file/sort",
            "file/sort/extension", "file/system_path", "file/update/hash",
            "file/upload/abort", "file/upload/auth", "file/upload/finish",
            "file/upload/getUploadUrls", "file/upload/listPart", "file/upload/pdir",
            "file/upload/pre", "file/v2/info/list", "file/v2/play",
            "file/v2/play/project", "member", "member/check",
            "offline/save_to/download_predict", "offline/save_to/progress", "offline/save_to/resource_patch",
            "offline/save_to/scene_predict", "products/sold/scene", "rich_text/preview",
            "security/judge/text", "series/tab/list", "share",
            "share/password", "share/sharepage/batch/detail", "share/sharepage/detail",
            "share/sharepage/dir", "share/sharepage/rich_text/preview", "share/sharepage/save",
            "share/sharepage/v2/detail", "share/sharepage/video_preview", "share/update",
            "share/update_list", "smart/save_to/info", "sptest/init",
            "sptest/report", "task", "task/latest",
            "task/status", "time", "url/sp/pick",
            "url/sp/report", "user/insight", "video_enhance/rights",
            "video_right/list", "wv_accel/rights", "wv_accel/rights/consume",
            "wv_super/rights", "wv_super/rights/consume",
        )

        fun endpointLabel(url: String?): String = endpoint(url) ?: "endpoint=outside_scope"

        private fun endpoint(url: String?): String? = try {
            val uri = url?.toUri()
            val path = uri?.encodedPath
            if (uri?.scheme != "https" || uri.host !in API_HOSTS ||
                (uri.port != -1 && uri.port != 443) || path == null ||
                !path.startsWith("/1/clouddrive/")
            ) null else {
                val suffix = path.removePrefix("/1/clouddrive/")
                val safePath = if (suffix in KNOWN_PATHS) suffix else "<unlisted>"
                "host=${uri.host} path=/1/clouddrive/$safePath"
            }
        } catch (_: RuntimeException) {
            null
        }

        private fun urlDeviceType(url: String): String = try {
            val values = url.toUri().getQueryParameters("dt")
            when (values.size) {
                0 -> "missing"
                1 -> deviceType(values.single())
                else -> "multiple"
            }
        } catch (_: RuntimeException) {
            "unreadable"
        }

        private fun deviceType(value: Any?): String = when (value) {
            "phone" -> "phone"
            "fold" -> "fold"
            "pad" -> "pad"
            null -> "missing"
            else -> "other"
        }

        private fun operationLabel(value: Any?): String =
            (value as? String)?.takeIf { OPERATION.matches(it) } ?: "other"

        private fun bodyDeviceType(bytes: ByteArray?): String {
            if (bytes == null) return "missing"
            if (bytes.size > MAX_BODY_CHARS) return "too_large"
            val field = bytes.toString(Charsets.UTF_8).split('&')
                .filter { it.substringBefore('=') == "client_info" }
            if (field.size != 1) return if (field.isEmpty()) "missing" else "multiple"
            val info = URLDecoder.decode(field.single().substringAfter('=', ""), "UTF-8")
            val values = info.split('`').filter { it.startsWith("dt:") }
            return when (values.size) {
                0 -> "missing"
                1 -> deviceType(values.single().substringAfter(':'))
                else -> "multiple"
            }
        }

        private fun businessFields(body: String?): String {
            if (body.isNullOrBlank()) return "format=empty"
            if (body.length > MAX_BODY_CHARS) return "format=too_large"
            return try {
                JsonReader(StringReader(body)).use { reader ->
                    if (reader.peek() != JsonToken.BEGIN_OBJECT) return "format=not_object"
                    val values = mutableMapOf<String, String>()
                    reader.beginObject()
                    while (reader.hasNext()) {
                        val name = reader.nextName()
                        if (name in BUSINESS_KEYS &&
                            (reader.peek() == JsonToken.NUMBER || reader.peek() == JsonToken.STRING)
                        ) {
                            val value = reader.nextString()
                            values[name] = if (NUMERIC.matches(value)) value else "non_numeric"
                        } else reader.skipValue()
                    }
                    reader.endObject()
                    if (values.isEmpty()) "format=json businessCode=missing"
                    else "format=json ${values.entries.joinToString(" ") { "${it.key}=${it.value}" }}"
                }
            } catch (_: Exception) {
                "format=unreadable"
            }
        }

        fun callerSummary(): String = try {
            Thread.currentThread().stackTrace.asSequence()
                .filter { it.className.startsWith("com.ucpro.") || it.className.startsWith("dv3.") ||
                        it.className.startsWith("kf1.") || it.className.startsWith("com.uc.base.account.") }
                .take(7).joinToString(">") { "${it.className}.${it.methodName}" }
                .ifEmpty { "unavailable" }
        } catch (_: RuntimeException) {
            "unavailable"
        }
    }
}
