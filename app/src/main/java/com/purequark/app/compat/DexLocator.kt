package com.purequark.app.compat

import android.annotation.SuppressLint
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
import java.lang.reflect.Modifier
import java.util.concurrent.ConcurrentHashMap

internal class DexLocator private constructor(
    context: Context,
    private val loader: ClassLoader,
    private val module: ModuleMain,
) {
    private val cache = context.getSharedPreferences("purequark_dex_cache_v2", Context.MODE_PRIVATE)
    private val profiles = context.getSharedPreferences("purequark_dex_profiles_v2", Context.MODE_PRIVATE)
    val fingerprint = StartupPerformance.measure(module, "dex.fingerprint") {
        HostFingerprint.create(context, module.moduleApplicationInfo)
    }
    private val paths = listOf(context.applicationInfo.sourceDir) + context.applicationInfo.splitSourceDirs.orEmpty()
    private var active: List<DexKitBridge>? = null
    private var batchDepth = 0
    private val failures = mutableSetOf<String>()
    private val pendingProfiles = ConcurrentHashMap<String, Method>()
    val hasPendingProfiles: Boolean get() = pendingProfiles.isNotEmpty()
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
    @Synchronized fun beginFullScan() {
        check(batchDepth == 0)
        cache.edit { clear(); putString("fingerprint", fingerprint) }
        failures.clear()
    }

    @Synchronized fun describeScan(action: () -> Unit): String {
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
        capturing?.put(key, "$source: ${DexMethod(method)}")
    }

    @Synchronized
    fun <T> query(action: (List<DexKitBridge>) -> T): T {
        val current = active
        if (current != null) return action(current)
        loadNative()
        val opened = mutableListOf<DexKitBridge>()
        active = opened
        try {
            StartupPerformance.measure(module, "dex.open") {
                for (path in paths) {
                    val hasDex = java.util.zip.ZipFile(path).use { zip ->
                        zip.entries().asSequence().any { dexName.matches(it.name) }
                    }
                    if (!hasDex) continue
                    val bridge = DexKitBridge.create(path)
                    opened += bridge
                    bridge.setThreadNum(2)
                }
            }
            active = opened
            return action(opened)
        } finally {
            if (batchDepth == 0) closeSession()
        }
    }

    @Synchronized
    fun <T> batch(action: () -> T): T {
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

    @Synchronized
    fun resolve(
        key: String,
        validate: (Method) -> Boolean,
        search: (List<DexKitBridge>) -> List<Method>,
    ): Method {
        check(key !in failures) { "Previously unresolved: $key" }
        cache.getString(key, null)?.let { descriptor ->
            val method = runCatching { DexMethod(descriptor).getMethodInstance(loader) }.getOrNull()
            if (method != null && validate(method)) {
                recordResolution(key,method,"缓存校验通过")
                return method.apply { isAccessible = true }
            }
            cache.edit { remove(key) }
        }
        try {
            val candidates = query(search).distinctBy { DexMethod(it).toString() }.filter(validate)
            check(candidates.size == 1) { "Expected unique match for $key, found ${candidates.size}" }
            val method = candidates.single().apply { isAccessible = true }
            cache.edit { putString(key, DexMethod(method).toString()) }
            recordResolution(key,method,"自动定位")
            module.record(Log.INFO, ModuleMain.TAG, "DEX_RESOLVED key=$key")
            return method
        } catch (error: Throwable) {
            failures += key
            module.record(Log.WARN, ModuleMain.TAG, "DEX_UNRESOLVED key=$key type=${error.javaClass.simpleName}")
            throw error
        }
    }

    @Synchronized
    fun pinned(owner: String, name: String, parameters: List<String>): Method {
        val key = "java:$owner#$name(${parameters.joinToString()})"
        if (baseline) {
            val type = Class.forName(owner, false, loader)
            val method = type.getDeclaredMethod(name, *parameters.map(::type).toTypedArray())
            method.isAccessible = true
            recordResolution(key,method,"已验证映射")
            if (!profiles.contains(key) && !cache.getBoolean("profile.checked:$key", false)) {
                pendingProfiles[key] = method
            }
            return method
        }
        val raw = profiles.getString(key, null)
        if (raw == null) {
            synchronized(this) {
                failures += key
                module.record(Log.WARN, ModuleMain.TAG, "DEX_NO_PROFILE key=$key")
            }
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
    @Synchronized fun learnPendingProfiles() {
        for ((key, method) in pendingProfiles.entries.toList()) {
            pendingProfiles.remove(key)
            runCatching {
                if (learn(key, method)) cache.edit { putBoolean("profile.checked:$key", true) }
            }.onFailure {
                module.record(Log.WARN, ModuleMain.TAG, "DEX_PROFILE_SKIPPED key=$key")
            }
        }
    }

    /** The proof is scoped to this APK/rule fingerprint and these exact method descriptors. */
    @Synchronized fun verifyCall(from: Method, to: Method) {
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

    // Running inside Quark: explicitly load this module's installed library, not a
    // same-named host library. Both paths come from framework-provided module metadata.
    @SuppressLint("UnsafeDynamicallyLoadedCode")
    private fun loadNative() {
        synchronized(DexLocator::class.java) {
            if (nativeLoaded) return
            val info = module.moduleApplicationInfo
            val extracted = File(info.nativeLibraryDir, "libdexkit.so")
            if (extracted.isFile) System.load(extracted.absolutePath)
            else System.load("${info.sourceDir}!/lib/arm64-v8a/libdexkit.so")
            nativeLoaded = true
        }
    }

    private fun JSONArray.strings(): List<String> = (0 until length()).map(::getString)

    companion object {
        private val dexName = Regex("classes[0-9]*\\.dex")
        @Volatile private var nativeLoaded = false
        @Volatile private var instance: DexLocator? = null

        @Synchronized
        fun get(context: Context, loader: ClassLoader, module: ModuleMain): DexLocator =
            instance ?: DexLocator(context, loader, module).also { instance = it }

        fun current(): DexLocator? = instance
    }
}
