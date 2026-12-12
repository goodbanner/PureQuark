package com.purequark.app.hook

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.os.Build
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import com.purequark.app.config.ModuleSettings
import com.purequark.app.debug.StartupPerformance
import com.purequark.app.compat.aot.AotPlan
import com.purequark.app.compat.aot.AotPlanCache
import com.purequark.app.compat.aot.DartEntryLocator
import com.purequark.app.compat.aot.DartSnapshot
import com.purequark.app.feature.popup.PopupAotPatch
import com.purequark.app.feature.popup.PopupRules
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.lang.reflect.Array as ReflectArray
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Discovers guarded Dart patches and loads only a private cache copy of libapp.so. */
internal object QuarkAotPatch {
    const val EVENT_MARKER = DartEntryLocator.MARKER
    const val EVENT_PAGE = DartEntryLocator.PAGE
    const val ASSET = "flutter_assets/${DartEntryLocator.ASSET}"

    class Prepared(
        val library: File,
        val overlay: File?,
        val iconBytes: ByteArray,
        val popupPatches: PopupAotPatch.Result,
        val entries: Set<String>,
        val rejectedEntries: Set<String>,
        val fromCache: Boolean,
    ) {
        fun mappedLibraryPath(): String? {
            val expected = Os.stat(library.absolutePath)
            val whitespace = Regex("\\s+")
            return File("/proc/self/maps").useLines { lines ->
                lines.mapNotNull { line ->
                    // A maps row has five metadata fields followed by its optional path.
                    val fields = line.trim().split(whitespace, limit = 6)
                    if (fields.size != 6 || 'x' !in fields[1] ||
                        fields[4].toLongOrNull() != expected.st_ino
                    ) return@mapNotNull null

                    val mappedPath = fields[5]
                    val mapped = try {
                        Os.stat(mappedPath)
                    } catch (_: ErrnoException) {
                        return@mapNotNull null
                    }
                    // /data/user/0 and /data/data can name the same private file.
                    // Match file identity, not path spelling or just the filename.
                    mappedPath.takeIf {
                        mapped.st_dev == expected.st_dev && mapped.st_ino == expected.st_ino
                    }
                }.firstOrNull()
            }
        }
    }

    fun prepare(
        module: ModuleMain,
        context: Context,
        moduleInfo: ApplicationInfo,
        settings: ModuleSettings.Snapshot,
        enableEntries: Boolean = true,
    ): Prepared = StartupPerformance.measure(module, "aot.prepare") {
        check(Process.is64Bit() && Build.SUPPORTED_ABIS.contains("arm64-v8a")) { "Unsupported process ABI" }
        val original = StartupPerformance.measure(module, "aot.read_library") { readLibrary(context) }
        val originalSha = StartupPerformance.measure(module, "aot.source_sha") { sha256(original) }
        val aotRules = PopupRules.Rule.entries.filter { it.backend == PopupRules.Backend.AOT }
        val allowed = AotPlan.entries + aotRules.map { it.key }
        val cache = AotPlanCache(File(context.noBackupFilesDir, "purequark/aot"), context.codeCacheDir,
            originalSha, allowed) { message ->
            if (message.contains("state=write_failed")) module.record(android.util.Log.WARN, ModuleMain.TAG, message)
            else module.detail(message)
        }
        var fromCache = false
        val cached = StartupPerformance.measure(module, "aot.plan_cache") {
            cache.read(original)
        }
        val plan = if (cached != null) {
            fromCache = true
            cached
        } else {
            val snapshot = StartupPerformance.measure(module, "aot.snapshot") { DartSnapshot(original) }
            val entryPlan = StartupPerformance.measure(module, "aot.entries") {
                runCatching { DartEntryLocator(snapshot).locate() }
                    .getOrElse { AotPlan("", emptyList(), AotPlan.entries) }
            }
            val popupPlan = StartupPerformance.measure(module, "aot.popups") { PopupAotPatch.discover(snapshot) }
            AotPlan(entryPlan.asset, entryPlan.groups + popupPlan.groups,
                entryPlan.rejected + popupPlan.rejected).also {
                cache.write(it)
            }
        }
        var iconBytes = byteArrayOf()
        var overlay: File? = null
        var requestedEntries = if (enableEntries) AotPlan.entries else emptySet()
        if (requestedEntries.isNotEmpty() && plan.groups.any { it.key == AotPlan.PERSONAL }) {
            try {
                check(plan.asset == DartEntryLocator.ASSET)
                iconBytes = ModuleIcon.flutterAsset(context, moduleInfo)
                overlay = File(context.codeCacheDir, "purequark-entry-v4-${sha256(iconBytes).take(24)}.apk")
                val archive = ByteArrayOutputStream().apply {
                    ZipOutputStream(this).use { zip ->
                        zip.putNextEntry(ZipEntry("assets/$ASSET"))
                        zip.write(iconBytes)
                        zip.closeEntry()
                    }
                }.toByteArray()
                if (!overlay.isFile || overlay.inputStream().use(::sha256) != sha256(archive)) writePrivateFile(overlay, archive)
                val probe = Prepared(File(context.codeCacheDir, "unused"), overlay, iconBytes,
                    PopupAotPatch.Result("", emptySet(), emptySet()), setOf(AotPlan.PERSONAL), emptySet(), fromCache)
                withEntryAsset(context.assets, probe).close()
            } catch (_: Exception) {
                // Missing resources/asset support must not disable the independent popup rules.
                requestedEntries = emptySet()
                iconBytes = byteArrayOf()
                overlay = null
            }
        } else if (plan.groups.none { it.key == AotPlan.PERSONAL }) {
            requestedEntries = emptySet()
        }
        val requestedPopups = aotRules.filter(settings::blocks).mapTo(linkedSetOf()) { it.key }
        val result = StartupPerformance.measure(module, "aot.apply") {
            plan.apply(original, requestedEntries + requestedPopups)
        }
        val entries = result.applied.intersect(AotPlan.entries)
        val rejectedEntries = if (enableEntries) AotPlan.entries - entries else emptySet()
        val popupResult = PopupAotPatch.Result(result.sha, result.applied.intersect(requestedPopups),
            result.rejected.intersect(requestedPopups))
        check(result.applied.isNotEmpty()) { "No compatible/enabled Dart patches" }
        val libraryName = "purequark-aot-v4-${result.sha.take(24)}.so"
        val library = File(context.codeCacheDir, libraryName)
        StartupPerformance.measure(module, "aot.library_cache") {
            if (!library.isFile || library.inputStream().use(::sha256) != result.sha) writePrivateFile(library, original)
        }
        Prepared(library, overlay, iconBytes, popupResult, entries, rejectedEntries, fromCache)
    }

    /**
     * Keep every original ApkAssets object, including dynamic assets and splits.
     * The extra archive overrides exactly one Flutter asset. The host manager is
     * never mutated; the new manager is supplied only to the Flutter JNI calls.
     */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    fun withEntryAsset(original: AssetManager, prepared: Prepared): AssetManager {
        if (prepared.entries.isEmpty()) return original
        val getAssets = AssetManager::class.java.getDeclaredMethod("getApkAssets")
            .apply { isAccessible = true }
        val existing = checkNotNull(getAssets.invoke(original))
        val apkAssetsClass = checkNotNull(existing.javaClass.componentType)
        val load = apkAssetsClass.getDeclaredMethod("loadFromPath", String::class.java)
            .apply { isAccessible = true }
        val extra = checkNotNull(load.invoke(null, checkNotNull(prepared.overlay).absolutePath))
        val count = ReflectArray.getLength(existing)
        val combined = ReflectArray.newInstance(apkAssetsClass, count + 1)
        for (index in 0 until count) ReflectArray.set(combined, index, ReflectArray.get(existing, index))
        ReflectArray.set(combined, count, extra)
        val manager = AssetManager::class.java.getDeclaredConstructor()
            .apply { isAccessible = true }.newInstance()
        try {
            AssetManager::class.java.getDeclaredMethod(
                "setApkAssets", combined.javaClass, Boolean::class.javaPrimitiveType!!,
            ).apply { isAccessible = true }.invoke(manager, combined, false)
            check(manager.open(ASSET).use { it.readBytes() }.contentEquals(prepared.iconBytes)) {
                "Flutter asset override was not selected"
            }
            return manager
        } catch (error: Throwable) {
            manager.close()
            throw error
        }
    }

    private fun readLibrary(context: Context): ByteArray {
        val info = context.applicationInfo
        val paths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
        for (path in paths) {
            ZipFile(path).use { zip ->
                val entry = zip.getEntry("lib/arm64-v8a/libapp.so")
                if (entry != null) {
                    check(entry.size in 1..100_000_000L) { "Unexpected library size" }
                    return zip.getInputStream(entry).use { readExact(it, entry.size.toInt()) }
                }
            }
        }
        val extracted = File(info.nativeLibraryDir, "libapp.so")
        check(extracted.length() in 1..100_000_000L) { "AOT library is unavailable" }
        return extracted.inputStream().use { readExact(it, extracted.length().toInt()) }
    }

    private fun readExact(input: InputStream, size: Int): ByteArray {
        val result = ByteArray(size)
        var offset = 0
        while (offset < result.size) {
            val count = input.read(result, offset, result.size - offset)
            check(count > 0) { "Truncated library" }
            offset += count
        }
        check(input.read() == -1) { "Library exceeds the expected size" }
        return result
    }

    private fun writePrivateFile(target: File, bytes: ByteArray) {
        val pending = File(target.parentFile, "${target.name}.pending")
        check(!pending.exists() || pending.delete()) { "Cannot discard incomplete private cache" }
        try {
            FileOutputStream(pending).use { output ->
                // Open first, then mark read-only before writing dynamic code (Android 14+).
                check(pending.setReadOnly()) { "Cannot protect private cache" }
                output.write(bytes)
                output.fd.sync()
            }
            check(pending.renameTo(target)) { "Cannot publish private cache" }
        } finally {
            if (pending.exists()) pending.delete()
        }
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).toHex()

    private fun sha256(input: InputStream): String {
        val digest = MessageDigest.getInstance("SHA-256")
        val buffer = ByteArray(64 * 1024)
        while (true) {
            val count = input.read(buffer)
            if (count == -1) break
            if (count > 0) digest.update(buffer, 0, count)
        }
        return digest.digest().toHex()
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
