package com.purequark.app.compat

import android.content.Context
import android.util.Log
import androidx.core.content.edit
import com.purequark.app.hook.ModuleMain
import com.purequark.app.debug.StartupPerformance
import org.json.JSONArray
import org.json.JSONObject
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Method
import java.lang.reflect.Field
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

internal class DexLocator private constructor(
    context: Context,
    private val loader: ClassLoader,
    private val module: ModuleMain,
) {
    private val artifactCache = File(context.codeCacheDir, "purequark")
    private val inputs = HostDexInputs.inspect(context)
    private val cache = context.getSharedPreferences("purequark_dex_cache_v2", Context.MODE_PRIVATE)
    private val profiles = context.getSharedPreferences("purequark_dex_profiles_v2", Context.MODE_PRIVATE)
    val fingerprint = StartupPerformance.measure(module, "dex.fingerprint") {
        HostFingerprint.create(context, module.moduleApplicationInfo, inputs)
    }
    private var environmentFailure: DexEnvironmentException? = null
    @Volatile private var subtitleNativeRequested = false
    private var active: List<DexKitBridge>? = null
    private var batchDepth = 0
    private val scanLock = Any()
    private val scanning = ThreadLocal<Boolean>()
    private val methods = DexResolvedCache<Method>()
    private val classes = DexResolvedCache<Class<*>>()
    private val fields = DexResolvedCache<Field>()
    private val pendingProfiles = ConcurrentHashMap<String, Method>()
    private var capturing: MutableMap<String,String>? = null
    @Volatile var lastScanDetail: String = ""
        private set
    @Suppress("DEPRECATION")
    val baseline = context.packageManager.getPackageInfo(context.packageName, 0).versionName == "10.22.5.1200"

    init {
        if (cache.getString("fingerprint", null) != fingerprint) {
            cache.edit {
                clear()
                putString("fingerprint", fingerprint)
            }
        }
    }

    /** Called by the serialized scan worker; verified cross-version profiles are retained. */
    fun beginFullScan() {
        requireScanning("full_scan")
        check(batchDepth == 0)
        cache.edit { clear(); putString("fingerprint", fingerprint) }
        methods.clear()
        classes.clear()
        fields.clear()
    }

    /** Only the serialized background queue may open DexKit sessions or record misses. */
    fun <T> scan(action: () -> T): T = synchronized(scanLock) {
        check(android.os.Looper.myLooper() != android.os.Looper.getMainLooper())
        scanning.set(true)
        environmentFailure = null
        try { action() } finally { closeSession(); environmentFailure = null; scanning.remove() }
    }

    private fun requireScanning(key: String) {
        if (scanning.get() != true) throw DexResolutionDeferred(key)
    }

    fun describeScan(action: () -> Unit): String {
        requireScanning("describe")
        check(capturing == null)
        val records = linkedMapOf<String,String>()
        capturing = records
        try {
            action()
            return records.entries.joinToString("\n") { (id,result) -> "$id → $result" }
        } finally {
            lastScanDetail = records.entries.joinToString("\n") { (id,result) -> "$id → $result" }
            capturing = null
        }
    }

    private fun recordResolution(key: String, method: Method, source: String) {
        if (scanning.get() == true) capturing?.put(key, "$source: ${DexMethod(method)}")
    }

    fun <T> query(action: (List<DexKitBridge>) -> T): T {
        requireScanning("dex_query")
        environmentFailure?.let { throw it }
        val current = active
        if (current != null) return action(current)
        val opened = mutableListOf<DexKitBridge>()
        try {
            try {
                loadNative()
                val paths = inputs.materialize(artifactCache) { module.record(Log.INFO, ModuleMain.TAG, it) }
                StartupPerformance.measure(module, "dex.open") {
                    for (path in paths) {
                        val bridge = DexKitBridge.create(path)
                        opened += bridge
                        bridge.setThreadNum(1)
                    }
                }
            } catch (error: Throwable) {
                for (bridge in opened.asReversed()) {
                    try { bridge.close() } catch (_: Throwable) { /* Preserve the initialization failure. */ }
                }
                val failure = error as? DexEnvironmentException ?: DexEnvironmentException("dex_open", error)
                environmentFailure = failure
                throw failure
            }
            active = opened
            return action(opened)
        } catch (error: LinkageError) {
            val failure = DexEnvironmentException("dex_query", error)
            environmentFailure = failure
            throw failure
        } finally {
            if (batchDepth == 0) closeSession()
        }
    }

    fun <T> batch(action: () -> T): T {
        if (scanning.get() != true) return action()
        batchDepth++
        try {
            return action()
        } finally {
            batchDepth--
            if (batchDepth == 0) closeSession()
        }
    }

    private fun closeSession() {
        val bridges = active
        active = null
        for (bridge in bridges.orEmpty().asReversed()) {
            try {
                bridge.close()
            } catch (_: Throwable) {
                // Continue closing the remaining APK sessions.
            }
        }
    }

    fun resolve(
        key: String,
        validate: (Method) -> Boolean,
        search: (List<DexKitBridge>) -> List<Method>,
    ): Method {
        methods.get(key, validate)?.let { method ->
            recordResolution(key, method, "内存缓存校验通过")
            return method
        }
        cache.getString(key, null)?.let { descriptor ->
            val method = runCatching { DexMethod(descriptor).getMethodInstance(loader).takeIf(validate) }.getOrNull()
            if (method != null) {
                recordResolution(key,method,"缓存校验通过")
                method.isAccessible = true
                methods.put(key, method)
                return method
            }
        }
        requireScanning(key)
        if (cache.contains("failed:$key")) throw DexMatchException("Previously unresolved: $key")
        try {
            val candidates = query(search).distinctBy { DexMethod(it).toString() }.filter(validate)
            if (candidates.size != 1) throw DexMatchException("Expected unique match for $key, found ${candidates.size}")
            val method = candidates.single().apply { isAccessible = true }
            cache.edit { putString(key, DexMethod(method).toString()) }
            methods.put(key, method)
            recordResolution(key,method,"自动定位")
            module.record(Log.INFO, ModuleMain.TAG, "DEX_RESOLVED key=$key")
            return method
        } catch (error: Throwable) {
            if (error is DexMatchException) cache.edit { remove(key); putString("failed:$key", error.message) }
            if (!DexScanFailure.environment(error)) {
                module.record(Log.WARN, ModuleMain.TAG, "DEX_UNRESOLVED key=$key type=${error.javaClass.simpleName}")
            }
            throw error
        }
    }

    fun pinned(owner: String, name: String, parameters: List<String>): Method {
        val key = "java:$owner#$name(${parameters.joinToString()})"
        if (baseline) {
            val type = Class.forName(owner, false, loader)
            val method = type.getDeclaredMethod(name, *parameters.map(::type).toTypedArray())
            method.isAccessible = true
            recordResolution(key,method,"已验证映射")
            if (scanning.get() == true && !profiles.contains(key) && !cache.getBoolean("profile.checked:$key", false)) {
                pendingProfiles[key] = method
            }
            return method
        }
        val raw = profiles.getString(key, null)
        if (raw == null) {
            requireScanning(key)
            module.record(Log.WARN, ModuleMain.TAG, "DEX_NO_PROFILE key=$key")
            error("No verified automatic rule for $key")
        }
        val profile = JSONObject(raw)
        val strings = profile.getJSONArray("strings").strings()
        check(strings.size >= 2) { "Profile requires multiple semantic anchors" }
        val returns = profile.getString("return")
        val params = profile.getJSONArray("params").strings()
        val static = profile.getBoolean("static")
        return resolve(key, { method ->
            canonical(method.returnType) == returns && method.parameterTypes.map(::canonical) == params &&
                    Modifier.isStatic(method.modifiers) == static
        }) { bridges ->
            bridges.flatMap { bridge ->
                bridge.findMethod {
                    matcher {
                        usingStrings(*strings.toTypedArray())
                        returnType(returns)
                        paramTypes(params)
                    }
                }.mapNotNull { it.reflect() }
            }
        }
    }

    /** Run after foreground hook installation, inside the background scan session. */
    fun learnPendingProfiles() {
        requireScanning("profiles")
        for ((key, method) in pendingProfiles.entries.toList()) {
            try {
                if (learn(key, method)) cache.edit { putBoolean("profile.checked:$key", true) }
                pendingProfiles.remove(key, method)
            } catch (error: Throwable) {
                if (DexScanFailure.environment(error)) {
                    module.record(Log.WARN, ModuleMain.TAG, "DEX_PROFILES_DEFERRED ${DexScanFailure.detail(error)}")
                    break
                }
                pendingProfiles.remove(key, method)
                module.record(Log.WARN, ModuleMain.TAG, "DEX_PROFILE_SKIPPED key=$key")
            }
        }
    }

    /** The proof is scoped to this APK/rule fingerprint and these exact method descriptors. */
    fun verifyCall(from: Method, to: Method) {
        val target = DexMethod(to).toString()
        val proof = "${DexMethod(from)} -> $target"
        val cacheKey = "relation:$proof"
        if (!cache.getBoolean(cacheKey, false)) {
            query { bridges ->
                check(bridges.mapNotNull { it.getMethodData(from) }.any { data ->
                    data.invokes.any { it.descriptor == target }
                }) { "Missing verified call relationship: $proof" }
            }
            cache.edit { putBoolean(cacheKey, true) }
        }
        recordResolution(cacheKey, from, "调用关系校验通过")
    }

    fun resolveClass(key: String, validate: (Class<*>) -> Boolean,
                     search: (List<DexKitBridge>) -> List<Class<*>>): Class<*> {
        classes.get(key, validate)?.let { return it }
        val cacheKey = "class:$key"
        cache.getString(cacheKey, null)?.let { name ->
            val type = runCatching { Class.forName(name, false, loader).takeIf(validate) }.getOrNull()
            if (type != null) { classes.put(key, type); return type }
        }
        requireScanning(cacheKey)
        if (cache.contains("failed:$cacheKey")) throw DexMatchException("Previously unresolved: $key")
        try {
            val candidates = query(search).distinct().filter(validate)
            if (candidates.size != 1) throw DexMatchException("Expected unique class for $key, found ${candidates.size}")
            val result = candidates.single()
            cache.edit { putString(cacheKey, result.name) }
            classes.put(key, result)
            capturing?.put(cacheKey, "自动定位: ${result.name}")
            return result
        } catch (error: Throwable) {
            if (error is DexMatchException) cache.edit { remove(cacheKey); putString("failed:$cacheKey", error.message) }
            throw error
        }
    }

    fun resolveField(key: String, validate: (Field) -> Boolean,
                     search: (List<DexKitBridge>) -> List<Field>): Field {
        fields.get(key, validate)?.let { return it }
        val cacheKey = "field:$key"
        cache.getString(cacheKey, null)?.let { descriptor ->
            val separator = descriptor.indexOf('#')
            val field = runCatching {
                require(separator > 0)
                Class.forName(descriptor.substring(0, separator), false, loader)
                    .getDeclaredField(descriptor.substring(separator + 1)).takeIf(validate)
            }.getOrNull()
            if (field != null) { field.isAccessible = true; fields.put(key, field); return field }
        }
        requireScanning(cacheKey)
        if (cache.contains("failed:$cacheKey")) throw DexMatchException("Previously unresolved: $key")
        try {
            val candidates = query(search).distinct().filter(validate)
            if (candidates.size != 1) throw DexMatchException("Expected unique field for $key, found ${candidates.size}")
            val field = candidates.single().apply { isAccessible = true }
            cache.edit { putString(cacheKey, "${field.declaringClass.name}#${field.name}") }
            fields.put(key, field)
            capturing?.put(cacheKey, "自动定位: ${field.declaringClass.name}#${field.name}")
            return field
        } catch (error: Throwable) {
            if (error is DexMatchException) cache.edit { remove(cacheKey); putString("failed:$cacheKey", error.message) }
            throw error
        }
    }

    private fun learn(key: String, method: Method): Boolean {
        if (profiles.contains(key)) return true
        return query { bridges ->
            val data = bridges.firstNotNullOfOrNull { it.getMethodData(method) } ?: return@query false
            val strings = data.usingStrings.filter {
                it.length >= 8 && !it.all(Char::isDigit) && !it.contains("surgeon", true)
            }.distinct().sorted()
            if (strings.size < 2) return@query true
            val profile = JSONObject().put("strings", JSONArray(strings))
                .put("return", data.returnTypeName)
                .put("params", JSONArray(data.paramTypeNames))
                .put("static", Modifier.isStatic(method.modifiers))
            val matches = bridges.flatMap { bridge ->
                bridge.findMethod {
                    matcher {
                        usingStrings(*strings.toTypedArray())
                        returnType(data.returnTypeName)
                        paramTypes(data.paramTypeNames)
                    }
                }
            }.map { it.descriptor }.distinct()
            if (matches.size == 1 && matches.single() == data.descriptor) {
                profiles.edit { putString(key, profile.toString()) }
            }
            true
        }
    }

    fun strings(bridges: List<DexKitBridge>, vararg anchors: String): List<MethodData> =
        bridges.flatMap { bridge ->
            bridge.findMethod { matcher { usingStrings(*anchors) } }
        }.distinctBy { it.descriptor }

    fun MethodData.reflect(): Method? = runCatching { getMethodInstance(loader) }.getOrNull()

    private fun canonical(type: Class<*>): String = if (type.isArray) type.canonicalName ?: type.name else type.name

    private fun type(name: String): Class<*> = when (name) {
        "boolean" -> Boolean::class.javaPrimitiveType!!
        "int" -> Int::class.javaPrimitiveType!!
        "long" -> Long::class.javaPrimitiveType!!
        else -> Class.forName(name, false, loader)
    }

    private fun loadNative() {
        ModuleNativeLibrary.load(module.moduleApplicationInfo, artifactCache, "libdexkit.so") {
            module.record(Log.INFO, ModuleMain.TAG, it)
        }
    }

    /** Installation consumes this library only after its worker has prepared it. */
    fun prepareSubtitleNative() {
        if (!subtitleNativeRequested) return
        ModuleNativeLibrary.load(module.moduleApplicationInfo, artifactCache, "libpurequark_subtitle_probe.so") {
            module.record(Log.INFO, ModuleMain.TAG, it)
        }
    }

    fun requireSubtitleNative() {
        if (ModuleNativeLibrary.isLoaded("libpurequark_subtitle_probe.so")) return
        subtitleNativeRequested = true
        throw DexResolutionDeferred("subtitle.native")
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)

    companion object {
        @Volatile private var instance: DexLocator? = null

        fun get(context: Context, loader: ClassLoader, module: ModuleMain): DexLocator {
            instance?.let { return it }
            return synchronized(DexLocator::class.java) {
                instance ?: DexLocator(context, loader, module).also { instance = it }
            }
        }

        fun current(): DexLocator? = instance
    }
}
