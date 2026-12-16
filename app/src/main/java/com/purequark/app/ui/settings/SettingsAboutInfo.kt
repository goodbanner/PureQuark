package com.purequark.app.ui.settings

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo

internal object SettingsAboutInfo {
    const val HOST_PACKAGE = "com.quark.browser"
    const val REPOSITORY = "https://github.com/GoodJoe-2049/PureQuark"
    val authors = listOf("GoodJoe-2049", "KEJIYUNB")

    data class Versions(val host: PackageInfo?, val module: PackageInfo?) {
        val moduleDebug: Boolean? get() = module?.applicationInfo?.let { it.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0 }

        fun summary(): String {
            val build = if (moduleDebug == true) "Debug" else "Release"
            return "夸克 ${host?.versionName ?: "未知"}\n$HOST_PACKAGE\n模块 ${module?.versionName ?: "未知"} ($build)"
        }
    }

    @Volatile private var modulePath: String? = null

    fun bind(info: ApplicationInfo) {
        modulePath = info.sourceDir
    }

    @Suppress("DEPRECATION")
    fun versions(context: Context): Versions {
        val current = modulePath
        val host = runCatching { context.packageManager.getPackageInfo(HOST_PACKAGE, 0) }.getOrNull()
        val module = if (current != null) {
            runCatching { context.packageManager.getPackageArchiveInfo(current, 0) }.getOrNull()
        } else {
            runCatching { context.packageManager.getPackageInfo(context.packageName, 0) }.getOrNull()
                ?.takeIf { it.packageName == "com.purequark.app" }
        }
        return Versions(host, module)
    }
}
