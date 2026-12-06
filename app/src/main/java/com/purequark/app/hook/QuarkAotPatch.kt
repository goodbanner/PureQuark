package com.purequark.app.hook

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.content.res.AssetManager
import android.os.Build
import android.os.Process
import android.system.ErrnoException
import android.system.Os
import com.purequark.app.config.ModuleSettings
import com.purequark.app.feature.popup.PopupAotPatch
import com.purequark.app.feature.popup.PopupRules
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.lang.reflect.Array as ReflectArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * Adapter for the inspected 10.22.5.1200 arm64 APK only.
 *
 * The snapshot allocation table has 1,852 clusters and 1,088,463 object refs.
 * _UserCenterHeaderState._buildRightAreaWidget (0x220c14c) binds the close
 * GestureDetector to closure ref 677825, whose entry is 0x220cebc.
 * Its BL at 0x220ced8 calls QkNavigation.popPage (0x440178).
 * UserCenterStat.homeClick's initializer at 0x220cf44 constructs its UTControl:
 * page=Page_user_center, component=return_click, spm=EVENT_MARKER.
 *
 * Personal entry changes (DriveEntryPatch documents the three Drive entries):
 * 1. NOP just the close closure's popPage call; its unused result is overwritten.
 * 2. Change the initializer's component LDR from pool[36948] (return_click)
 *    to pool[36949] (the existing spm string). No string/hash table is edited.
 * 3. At 0x220c98c, pass Dart null (x22) instead of the theme color (x8) to
 *    this entry's SvgPicture.asset call at 0x220c998. Its argument descriptor
 *    (pool[36945], ref 777225) names only "color". This preserves the module
 *    icon's colors without changing the shared constructor or nearby icons.
 *
 * FlutterJNI.init accepts --aot-shared-library-name, verified through MT.
 * Only a private cache copy is patched. The installed APK/SO stays untouched.
 */
internal object QuarkAotPatch {
    const val EVENT_MARKER = "a2s0k.user_center.tool_bar.return"
    const val EVENT_PAGE = "Page_user_center"
    const val ASSET = "flutter_assets/assets/res/day/images/usercenter/user_center_cancel.svg"

    private const val ORIGINAL_SHA =
        "28ca05dfcfa3dd17809b93aae003dfe3aadbeb277f98e9b36d6b89ed9bf9fccd"
    private const val ENGINE_SHA =
        "bfb466159ffce088811daf62455acb4f9f130f6e4b7fd0dc93ba2a7185dd3fdc"
    private const val PATCHED_SHA =
        "890ea43f4d93bbc99325f0fad6bed29b38527ee3fbaa5c4e2a8f10896c04d1d4"
    private const val APP_SIZE = 72_801_096
    private const val ENGINE_SIZE = 12_235_664
    private const val POP_CALL = 0x220ced8
    private const val EVENT_LOAD = 0x220cf60
    private const val ICON_COLOR_ARGUMENT = 0x220c98c

    class Prepared(
        val library: File,
        val overlay: File,
        val iconBytes: ByteArray,
        val popupPatches: PopupAotPatch.Result,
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
        context: Context,
        moduleInfo: ApplicationInfo,
        settings: ModuleSettings.Snapshot,
    ): Prepared {
        check(Process.is64Bit() && Build.SUPPORTED_ABIS.contains("arm64-v8a")) {
            "Unsupported process ABI"
        }
        check(hostVersion(context) == PopupRules.SUPPORTED_VERSION) { "Unsupported Quark version" }
        val iconBytes = ModuleIcon.flutterAsset(context, moduleInfo)
        check(readLibrary(context, "libflutter.so", ENGINE_SIZE).let(::sha256) == ENGINE_SHA) {
            "Flutter engine digest differs from the inspected APK"
        }
        val bytes = readLibrary(context, "libapp.so", APP_SIZE)
        check(sha256(bytes) == ORIGINAL_SHA) { "Dart snapshot digest differs from the inspected APK" }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        check(buffer.getInt(POP_CALL) == 0x9788cca8.toInt()) { "Close call mismatch" }
        check(buffer.getInt(EVENT_LOAD) == 0xb942b12e.toInt()) { "Event load mismatch" }
        check(buffer.getInt(ICON_COLOR_ARGUMENT) == 0xf90001e8.toInt()) { "Icon color argument mismatch" }
        buffer.putInt(POP_CALL, 0xd503201f.toInt())
        buffer.putInt(EVENT_LOAD, 0xb942b92e.toInt())
        // STR x22, [x15]: color: null for this SvgPicture.asset invocation only.
        buffer.putInt(ICON_COLOR_ARGUMENT, 0xf90001f6.toInt())
        DriveEntryPatch.apply(bytes)
        check(sha256(bytes) == PATCHED_SHA) { "Patched snapshot verification failed" }

        val popupPatches = PopupAotPatch.apply(bytes, settings, PATCHED_SHA)
        val expectedSha = popupPatches.expectedSha
        check(sha256(bytes) == expectedSha) { "Popup snapshot verification failed" }
        // Each combination has a separate immutable cache file.
        val library = File(context.codeCacheDir, "purequark-aot-v3-${expectedSha.take(16)}.so")
        if (!library.isFile || library.inputStream().use(::sha256) != expectedSha) {
            writePrivateFile(library, bytes)
        }
        val overlay = File(context.codeCacheDir, "purequark-entry-v3-assets.apk")
        val archive = ByteArrayOutputStream().apply {
            ZipOutputStream(this).use { zip ->
                zip.putNextEntry(ZipEntry("assets/$ASSET"))
                zip.write(iconBytes)
                zip.closeEntry()
            }
        }.toByteArray()
        writePrivateFile(overlay, archive)
        return Prepared(library, overlay, iconBytes, popupPatches)
    }

    /**
     * Keep every original ApkAssets object, including dynamic assets and splits.
     * The extra archive overrides exactly one Flutter asset. The host manager is
     * never mutated; the new manager is supplied only to the Flutter JNI calls.
     */
    @SuppressLint("DiscouragedPrivateApi", "PrivateApi")
    fun withEntryAsset(original: AssetManager, prepared: Prepared): AssetManager {
        val getAssets = AssetManager::class.java.getDeclaredMethod("getApkAssets")
            .apply { isAccessible = true }
        val existing = checkNotNull(getAssets.invoke(original))
        val apkAssetsClass = checkNotNull(existing.javaClass.componentType)
        val load = apkAssetsClass.getDeclaredMethod("loadFromPath", String::class.java)
            .apply { isAccessible = true }
        val extra = checkNotNull(load.invoke(null, prepared.overlay.absolutePath))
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

    private fun hostVersion(context: Context): String? {
        val manager = context.packageManager
        val info = if (Build.VERSION.SDK_INT >= 33) {
            manager.getPackageInfo(context.packageName, PackageManager.PackageInfoFlags.of(0))
        } else {
            @Suppress("DEPRECATION")
            manager.getPackageInfo(context.packageName, 0)
        }
        return info.versionName
    }

    private fun readLibrary(context: Context, name: String, size: Int): ByteArray {
        val info = context.applicationInfo
        val paths = listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()
        for (path in paths) {
            ZipFile(path).use { zip ->
                val entry = zip.getEntry("lib/arm64-v8a/$name")
                if (entry != null) {
                    check(entry.size == size.toLong()) { "Unexpected $name size" }
                    return zip.getInputStream(entry).use { readExact(it, size) }
                }
            }
        }
        val extracted = File(info.nativeLibraryDir, name)
        check(extracted.length() == size.toLong()) { "Inspected $name is unavailable" }
        return extracted.inputStream().use { readExact(it, size) }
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
        val pending = File(target.parentFile, target.name + ".pending")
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
