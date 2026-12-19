package com.purequark.app.feature.video.diagnostics

import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.feature.video.options.VideoOptionsHook
import android.net.Uri
import android.os.SystemClock
import java.lang.ref.WeakReference
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.lang.reflect.Proxy
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.WeakHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import org.json.JSONTokener

/**
 * Optional, read-only observer. No URLs, headers, cookies, file names or account
 * IDs are logged. Media/source references are salted anew for every process.
 * A selected label, a returned stream and a decoded frame are separate evidence.
 */
internal class VideoPlaybackDiagnostics(private val hooks: VideoHookGroup) {
    private data class Request(
        val id: Int,
        val media: String,
        val selectionHint: Int,
        val started: Long,
        val completed: AtomicBoolean = AtomicBoolean(),
    )

    private val lines = AtomicInteger()
    private val requests = AtomicInteger()
    private val selections = AtomicInteger()
    private val warned = AtomicBoolean()
    private val salt = ByteArray(32).also { SecureRandom().nextBytes(it) }
    private val lock = Any()
    private val lastSelection = LinkedHashMap<String, Int>()
    private val streamRequests = LinkedHashMap<String, MutableSet<Int>>()
    private val sourceAliases = LinkedHashMap<String, String>()
    private val adapterLayouts = WeakHashMap<Any, WeakReference<Any>>()
    private val submittedSources = WeakHashMap<Any, String>()
    private val adapterMethods = mutableSetOf<Method>()
    private val started = SystemClock.elapsedRealtime()

    fun install() {
        installSelections()
        installRepository()
        installPlayer()
        event("CONFIG", "revision=1 maxRequests=$REQUEST_LIMIT maxLines=$LINE_LIMIT bitrateUnits=host_raw")
    }

    private fun installSelections() {
        val panel = VideoOptionsHook.PANEL
        val video = VideoOptionsHook.VIDEO
        hooks.hook(hooks.method($$"$$panel$b", "b", "$video.model.Resolution", "boolean")) { chain ->
            observe {
                if (chain.getArg(1) == true) {
                    selection(field(chain.thisObject, "b"), "quality", get(chain.getArg(0), "getName"))
                }
            }
            chain.proceed()
        }
        hooks.hook(hooks.method(panel, "z", "$video.model.AudioEffect")) { chain ->
            observe {
                val controller = field(chain.thisObject, "c")
                val store = get(get(controller, "l"), "getValue")
                selection(store, "audio", chain.getArg(0))
            }
            chain.proceed()
        }
        hooks.hook(hooks.method(VideoOptionsHook.FILTER, "d", "java.lang.String")) { chain ->
            observe { selection(field(chain.thisObject, "b"), "filter", chain.getArg(0)) }
            chain.proceed()
        }
    }

    private fun selection(store: Any?, kind: String, value: Any?) {
        val media = media(state(store))
        val id = selections.incrementAndGet()
        if (media != "na") synchronized(lock) {
            lastSelection[media] = id
            trim(lastSelection)
        }
        event("SELECT", "sid=$id media=$media kind=$kind target=${token(value)}")
    }

    private fun installRepository() {
        val continuation = hooks.type("kotlin.coroutines.Continuation")
        val resume = continuation.getMethod("resumeWith", Any::class.java)
        val suspended = hooks.type("kotlin.coroutines.intrinsics.CoroutineSingletons")
            .getField("COROUTINE_SUSPENDED").get(null)
        for (name in listOf("e", "f")) {
            val method = hooks.method(
                "${VideoOptionsHook.VIDEO}.repository.CloudPlayerRepository", name,
                "java.util.Map", "kotlin.coroutines.Continuation",
            )
            hooks.hook(method) { chain ->
                // The host re-enters with map=null when its coroutine resumes.
                // Only wrap the initial caller, never the host's state machine.
                val parameters = chain.getArg(0) as? Map<*, *>
                val originalContinuation = chain.getArg(1)
                var request: Request? = null
                var replacement: Any? = null
                if (parameters != null && originalContinuation != null && lines.get() < LINE_LIMIT) {
                    observe {
                        if (requests.get() < REQUEST_LIMIT) {
                            val id = requests.incrementAndGet()
                            if (id <= REQUEST_LIMIT) {
                                val media = reference(scalar(parameters["fid"]))
                                val hint = synchronized(lock) { lastSelection[media] ?: 0 }
                                val record = Request(id, media, hint, SystemClock.elapsedRealtime())
                                replacement = Proxy.newProxyInstance(
                                    hooks.loader, arrayOf(continuation),
                                ) { _, called, arguments ->
                                    if (called == resume) {
                                        observe { complete(record, arguments?.getOrNull(0)) }
                                    }
                                    // Forward context, result, cancellation and exceptions unchanged.
                                    invoke(called, originalContinuation, *(arguments ?: emptyArray()))
                                }
                                request = record
                                event("REQUEST", "rid=$id media=$media sidHint=$hint " +
                                        "selectionLink=latest_for_media api=$name " +
                                        "resolution=${token(scalar(parameters["resolution"]))} " +
                                        "useRight=${token(scalar(parameters["use_right"]))} " +
                                        "audioRight=${token(scalar(parameters["use_audio_right"]))}")
                            }
                        }
                    }
                }
                val args = if (request != null && replacement != null) {
                    chain.args.toTypedArray().also { it[1] = replacement }
                } else null
                // Keep the host invocation outside any fail-open telemetry catch.
                val result = try {
                    if (args == null) chain.proceed() else chain.proceed(args)
                } catch (error: Throwable) {
                    request?.let { record ->
                        observe { failure(record, error) }
                    }
                    throw error
                }
                if (result !== suspended) request?.let { record ->
                    observe { complete(record, result) }
                }
                result
            }
        }
    }

    private fun complete(request: Request, returned: Any?) {
        if (!request.completed.compareAndSet(false, true)) return
        var result = returned
        // Suspend Result<T> is boxed when delivered through resumeWith; direct
        // returns are unboxed. Use the host Kotlin class, not the module's copy.
        repeat(2) {
            if (result?.javaClass?.name == "kotlin.Result") {
                result = get(result, "unbox-impl")
            }
        }
        if (result?.javaClass?.name == $$"kotlin.Result$Failure") {
            reportFailure(request, field(result, "exception"))
            return
        }
        val playInfo = if (result?.javaClass?.name == "${VideoOptionsHook.VIDEO}.model.PlayInfoData") {
            get(result, "getPlayInfo")
        } else result
        val streams = get(playInfo, "getVideoList") as? List<*>
        event("RESPONSE", "rid=${request.id} media=${request.media} sidHint=${request.selectionHint} " +
                "elapsedMs=${SystemClock.elapsedRealtime() - request.started} " +
                "outcome=${if (streams == null) "unrecognized" else "parsed_success"} " +
                "streams=${streams?.size ?: -1}")
        streams?.take(STREAM_LIMIT)?.forEach { resolution ->
            val info = get(resolution, "getVideoInfo")
            val ref = reference(get(info, "getUrl") as? String)
            if (ref != "na") synchronized(lock) {
                val ids = streamRequests.getOrPut(ref) { linkedSetOf() }
                ids.add(request.id)
                if (ids.size > 8) ids.remove(ids.first())
                trim(streamRequests)
            }
            event("STREAM", "rid=${request.id} media=${request.media} ref=$ref " +
                    "name=${token(get(resolution, "getName"))} " +
                    "access=${token(field(resolution, "accessAble"))} " +
                    "right=${token(get(resolution, "getRight"))} " +
                    "trans=${token(get(resolution, "getTransStatus"))} " + videoInfo(info))
        }
        if (streams != null && streams.size > STREAM_LIMIT) {
            event("STREAM_TRUNCATED", "rid=${request.id} total=${streams.size}")
        }
    }

    private fun failure(request: Request, error: Throwable) {
        if (request.completed.compareAndSet(false, true)) reportFailure(request, error)
    }

    private fun reportFailure(request: Request, error: Any?) {
        event("RESPONSE", "rid=${request.id} media=${request.media} sidHint=${request.selectionHint} " +
                "outcome=error code=${number(get(error, "getCode"))} " +
                "type=${token(error?.javaClass?.simpleName)}")
        // Exception messages can contain the complete response body or URL.
    }

    private fun installPlayer() {
        val layout = VideoOptionsHook.LAYOUT
        val listener = $$"$$layout$initVideoViewListener$1"
        hooks.hook(hooks.method(layout, "setPlaySource", "boolean")) { chain ->
            observe {
                chain.thisObject?.let { owner ->
                    bindAdapter(owner)
                    event("SOURCE_MODEL", context(owner))
                }
            }
            chain.proceed()
        }
        // Track the exact datasource -> serialized datasource mapping without
        // dumping either string. This also covers ordinary smooth switches.
        hooks.hook(hooks.method("${VideoOptionsHook.VIDEO}.f", "k",
            "java.lang.String", "java.util.Map", "java.util.Map")) { chain ->
            val result = chain.proceed()
            observe {
                val raw = reference(chain.getArg(0) as? String)
                val encoded = reference(result as? String)
                if (raw != "na" && encoded != "na") synchronized(lock) {
                    sourceAliases[encoded] = raw
                    trim(sourceAliases)
                }
            }
            result
        }
        hooks.hook(hooks.method(listener, "onPrepared", "int", "int", "int")) { chain ->
            val result = chain.proceed()
            observe {
                val owner = field(chain.thisObject, "a")
                event("PREPARED", context(owner) +
                        " durationRaw=${number(chain.getArg(0))} " +
                        "width=${number(chain.getArg(1))} height=${number(chain.getArg(2))}")
                actual(owner, "prepared")
            }
            result
        }
        hooks.hook(hooks.method(listener, "onInfo", "int", "int", "long",
            "java.lang.String", "java.util.HashMap")) { chain ->
            val result = chain.proceed()
            observe {
                val code = chain.getArg(0) as? Int
                if (code != null && code in INFO_CODES) {
                    val owner = field(chain.thisObject, "a")
                    val extras = chain.getArg(4) as? Map<*, *>
                    val ref = if (code == 635) reference(chain.getArg(3) as? String) else "na"
                    // The host can ignore a stale smooth-switch callback. Keep
                    // its source separate from the latest submitted source.
                    event("INFO", context(owner) +
                            " code=$code result=${number(chain.getArg(1))} " +
                            "extra=${number(chain.getArg(2))} callbackRef=$ref " +
                            "callbackRids=${origins(ref)} " +
                            "adaptive=${token(extras?.get("adaptive_stream"))} " +
                            "quality=${token(extras?.get("quality"))} " +
                            "audioTrack=${number(extras?.get("audio_track_index"))}")
                    if (code == 3 || code == 626 || code == 635 || code == 665) {
                        actual(owner, "info_$code")
                    }
                }
            }
            result
        }
        hooks.hook(hooks.method(listener, "onError", "int", "int", "java.lang.String")) { chain ->
            observe {
                event("PLAYER_ERROR", context(field(chain.thisObject, "a")) +
                        " what=${number(chain.getArg(0))} extra=${number(chain.getArg(1))}")
            }
            chain.proceed()
        }
        for (name in listOf("onPrepareBegin", "onStart", "onPause", "onCompletion", "onDestroy")) {
            hooks.hook(hooks.method(listener, name)) { chain ->
                observe {
                    val owner = field(chain.thisObject, "a")
                    event("LIFECYCLE", context(owner) + " event=$name")
                    if (name == "onDestroy" && owner != null) synchronized(lock) {
                        submittedSources.remove(owner)
                    }
                }
                chain.proceed()
            }
        }
    }

    @Synchronized
    private fun bindAdapter(owner: Any) {
        val adapter = field(owner, "F") ?: return
        synchronized(lock) { adapterLayouts[adapter] = WeakReference(owner) }
        val methods = listOf(
            adapter.javaClass.getMethod("setVideoURI", String::class.java, Map::class.java),
            adapter.javaClass.getMethod("setVideoURI", Uri::class.java, Map::class.java),
            adapter.javaClass.getMethod("setOption", String::class.java, String::class.java),
        )
        for (method in methods) {
            if (method in adapterMethods || adapterMethods.size >= 24) continue
            hooks.hook(method) { chain ->
                val result = chain.proceed()
                observe {
                    val layout = synchronized(lock) { adapterLayouts[chain.thisObject]?.get() }
                    if (layout != null) {
                        if (method.name == "setVideoURI") {
                            val ref = sourceReference(chain.getArg(0)?.toString())
                            synchronized(lock) { submittedSources[layout] = ref }
                            event("SUBMIT", context(layout) + " ref=$ref responseRids=${origins(ref)}")
                        } else {
                            val key = chain.getArg(0) as? String
                            if (key != null && key in OPTION_KEYS) {
                                val ref = if (key == "rw.instance.smooth_switch_video") {
                                    sourceReference(chain.getArg(1) as? String)
                                } else "na"
                                if (ref != "na" && result == true) synchronized(lock) {
                                    submittedSources[layout] = ref
                                }
                                event("OPTION", context(layout) +
                                        " key=$key accepted=${token(result)} candidateRef=$ref " +
                                        "audioEffect=${if (key == "rw.instance.aem_effects") token(chain.getArg(1)) else "na"} " +
                                        "responseRids=${origins(ref)}")
                            }
                        }
                    }
                }
                result
            }
            adapterMethods.add(method)
        }
    }

    private fun actual(owner: Any?, stage: String) {
        val adapter = field(owner, "F") ?: return
        val metadata = get(adapter, "J0")
        val getOption = adapter.javaClass.getMethod("getOption", String::class.java)
            .apply { isAccessible = true }
        fun option(key: String): Any? = runCatching { invoke(getOption, adapter, key) }.getOrNull()
        event("ACTUAL", context(owner) + " stage=$stage " +
                "playing=${token(get(adapter, "isPlaying"))} " +
                "codec=${token(option("ro.instance.datasouce_video_codec_name"))} " +
                "bitrateRaw=${number(option("ro.instance.info_media_bitrate"))} " +
                "fps=${number(option("ro.metadata.fps"))} " +
                "metadataValid=${token(get(metadata, "isValid"))} " +
                "containerBitrateRaw=${number(field(metadata, "bitrate"))}")
        // Track metadata describes available tracks, not proof that a track is
        // selected. Actual decoded dimensions are emitted by onPrepared above.
        (field(metadata, "trackList") as? List<*>)?.take(8)?.forEach { track ->
            event("TRACK", "scope=available stage=$stage player=${player(owner)} " +
                    "type=${number(field(track, "type"))} index=${number(field(track, "index"))} " +
                    "codec=${token(field(track, "codecName"))} " +
                    "width=${number(field(track, "videoWidth"))} height=${number(field(track, "videoHeight"))}")
        }
    }

    private fun context(owner: Any?): String {
        val state = state(get(owner, "getItemStore"))
        val resolution = get(state, "getCurrentResolution")
        val info = get(resolution, "getVideoInfo")
        val submitted = synchronized(lock) { submittedSources[owner] } ?: "na"
        return "player=${player(owner)} media=${media(state)} " +
                "modelName=${token(get(resolution, "getName"))} " +
                "modelRef=${reference(get(info, "getUrl") as? String)} " +
                "submittedRef=$submitted responseRids=${origins(submitted)}"
    }

    private fun videoInfo(info: Any?): String =
        "resolution=${token(get(info, "getResolution"))} " +
                "width=${number(get(info, "getWidth"))} height=${number(get(info, "getHeight"))} " +
                "bitrateRaw=${number(get(info, "getBitrate"))} fps=${number(get(info, "getFps"))} " +
                "codec=${token(get(info, "getCodec"))} format=${token(get(info, "getFormat"))}"

    private fun state(store: Any?): Any? = get(get(store, "j"), "getValue")
    private fun media(state: Any?): String = reference(get(state, "getFid") as? String)
    private fun player(owner: Any?): String =
        if (owner == null) "na" else Integer.toHexString(System.identityHashCode(owner))

    private fun sourceReference(value: String?): String {
        val ref = reference(value)
        return synchronized(lock) { sourceAliases[ref] ?: ref }
    }

    private fun origins(ref: String): String = synchronized(lock) {
        streamRequests[ref]?.joinToString(",") ?: "unknown"
    }

    private fun reference(value: String?): String {
        if (value.isNullOrEmpty()) return "na"
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(salt)
        return digest.digest(value.toByteArray(Charsets.UTF_8)).take(8)
            .joinToString("") { "%02x".format(it.toInt() and 0xff) }
    }

    private fun scalar(value: Any?): String? {
        if (value == null) return null
        val raw = value.toString()
        return runCatching { JSONTokener(raw).nextValue() as? String }.getOrNull() ?: raw
    }

    private fun token(value: Any?): String {
        val text = when (value) {
            null -> return "na"
            is Enum<*> -> value.name
            is String, is Number, is Boolean -> value.toString()
            else -> return "unknown"
        }
        return if (text.length in 1..64 && SAFE_TOKEN.matches(text)) text else "redacted"
    }

    private fun number(value: Any?): String {
        val text = value?.toString() ?: return "na"
        return if (text.length <= 32 && text.toDoubleOrNull()?.isFinite() == true) text else "na"
    }

    private fun get(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            invoke(target.javaClass.getMethod(name).apply { isAccessible = true }, target)
        }.getOrNull()
    }

    private fun field(target: Any?, name: String): Any? {
        if (target == null) return null
        return runCatching {
            target.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(target)
        }.getOrNull()
    }

    private fun invoke(method: Method, target: Any?, vararg args: Any?): Any? = try {
        method.invoke(target, *args)
    } catch (error: InvocationTargetException) {
        throw (error.cause ?: error)
    }

    private fun <V> trim(map: LinkedHashMap<String, V>) {
        if (map.size > 256) map.remove(map.keys.first())
    }

    private fun observe(action: () -> Unit) {
        if (lines.get() >= LINE_LIMIT) return
        try {
            action()
        } catch (error: Throwable) {
            if (warned.compareAndSet(false, true)) {
                try { event("OBSERVER_GAP", "type=${token(error.javaClass.simpleName)}") } catch (_: Throwable) { /* Observation is optional. */ }
            }
        }
    }

    private fun event(name: String, details: String) {
        if (hooks.scanOnly) return
        val count = lines.incrementAndGet()
        if (count <= LINE_LIMIT) {
            hooks.module.detail(
                "VIDEO_$name tMs=${SystemClock.elapsedRealtime() - started} $details")
        }
        if (count == LINE_LIMIT) {
            hooks.module.detail("VIDEO_LIMIT reached=$LINE_LIMIT")
        }
    }

    private companion object {
        const val REQUEST_LIMIT = 60
        const val LINE_LIMIT = 600
        const val STREAM_LIMIT = 24
        val SAFE_TOKEN = Regex("[A-Za-z0-9_.:+-]+")
        val INFO_CODES = setOf(3, 626, 635, 644, 656, 665, 670, 671, 672, 674, 701, 702)
        val OPTION_KEYS = setOf(
            "rw.instance.smooth_switch_video", "rw.instance.aem_effects",
            "rw.instance.auto_rendering_filter", "rw.instance.add_filter",
            "rw.instance.update_filter_parameters", "rw.instance.remove_filter",
        )
    }
}
