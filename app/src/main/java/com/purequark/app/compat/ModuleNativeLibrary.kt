package com.purequark.app.compat

import android.annotation.SuppressLint
import android.content.pm.ApplicationInfo
import android.os.Build
import android.os.Process
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.ZipFile

/** Loaded in the module's own ClassLoader so JNI lookup and framework native callbacks stay paired. */
internal object ModuleNativeLibrary {
    private val loaded: MutableSet<String> = ConcurrentHashMap.newKeySet()

    fun isLoaded(name: String): Boolean = name in loaded

    @SuppressLint("UnsafeDynamicallyLoadedCode")
    @Synchronized fun load(info: ApplicationInfo, cache: File, name: String, report: (String) -> Unit) {
        if (name in loaded) return
        require(name.matches(Regex("lib[A-Za-z0-9_]+\\.so")))
        val failures = mutableListOf<Throwable>()
        val installed = info.nativeLibraryDir?.let { File(it, name) }
        if (installed?.isFile == true) {
            try {
                System.load(installed.absolutePath)
                loaded += name
                report("MODULE_NATIVE_READY library=$name source=framework path=${installed.absolutePath}")
                return
            } catch (error: UnsatisfiedLinkError) { failures += error }
        }
        try {
            val apk = info.sourceDir ?: throw IOException("Module APK path is missing")
            val abis = if (Process.is64Bit()) Build.SUPPORTED_64_BIT_ABIS else Build.SUPPORTED_32_BIT_ABIS
            ZipFile(apk).use { zip ->
                val entry = abis.firstNotNullOfOrNull { abi -> zip.getEntry("lib/$abi/$name") }
                    ?: throw IOException("Module library is unavailable for process ABI")
                val directory = File(cache, "native/${entry.crc}-${entry.size}")
                val file = ModuleArtifactCache.extract(zip, entry, directory, name, 32L * 1024 * 1024)
                System.load(file.absolutePath)
                loaded += name
                report("MODULE_NATIVE_READY library=$name source=module_apk entry=${entry.name} compression=${entry.method} path=${file.absolutePath}")
            }
        } catch (error: Throwable) {
            failures.forEach(error::addSuppressed)
            throw DexEnvironmentException("native_load:$name", error)
        }
    }
}
