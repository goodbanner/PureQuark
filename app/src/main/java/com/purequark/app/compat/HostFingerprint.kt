package com.purequark.app.compat

import android.content.Context
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest

internal object HostFingerprint {
    fun create(context: Context, moduleInfo: android.content.pm.ApplicationInfo? = null,
               inputs: HostDexInputs = HostDexInputs.inspect(context)): String {
        val digest = MessageDigest.getInstance("SHA-256")
        digest.update(inputs.identity.toByteArray())
        moduleInfo?.let { info ->
            val moduleFile = File(info.sourceDir)
            digest.update("${moduleFile.absolutePath}:${moduleFile.length()}:${moduleFile.lastModified()}:debug-scan-1".toByteArray())
        }
        @Suppress("DEPRECATION")
        val pkg = context.packageManager.getPackageInfo(context.packageName, 0)
        val version = PackageInfoCompat.getLongVersionCode(pkg)
        digest.update("$version:${pkg.lastUpdateTime}:rules-4-effective-inputs-native-cache".toByteArray())
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}
