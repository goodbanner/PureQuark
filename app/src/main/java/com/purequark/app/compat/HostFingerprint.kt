package com.purequark.app.compat

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

internal object HostFingerprint {
    private val dexName = Regex("classes[0-9]*\\.dex")
    fun create(context: Context, moduleInfo: android.content.pm.ApplicationInfo? = null): String {
        val info = context.applicationInfo
        val paths = (listOf(info.sourceDir) + info.splitSourceDirs.orEmpty()).sorted()
        val digest = MessageDigest.getInstance("SHA-256")
        for (path in paths) {
            val file = File(path)
            digest.update("$path:${file.length()}:${file.lastModified()}".toByteArray())
            ZipFile(file).use { zip ->
                val entries = zip.entries().asSequence()
                    .filter { dexName.matches(it.name) }
                    .sortedBy { it.name }.toList()
                for (entry in entries) {
                    digest.update("${entry.name}:${entry.crc}:${entry.size}".toByteArray())
                }
            }
        }
        moduleInfo?.let { info ->
            val moduleFile = File(info.sourceDir)
            digest.update("${moduleFile.absolutePath}:${moduleFile.length()}:${moduleFile.lastModified()}:debug-scan-1".toByteArray())
        }
        @Suppress("DEPRECATION")
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = PackageInfoCompat.getLongVersionCode(pkg)
        digest.update("$version:${pkg.lastUpdateTime}:rules-2".toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
