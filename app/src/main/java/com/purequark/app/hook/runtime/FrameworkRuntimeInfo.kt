package com.purequark.app.hook.runtime

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import io.github.libxposed.api.XposedInterface
import java.util.Locale
import java.util.zip.ZipFile

internal object FrameworkRuntimeInfo {
    private data class Framework(
        val apiVersion: Int?,
        val name: String?,
        val version: String?,
        val versionCode: Long?,
        val properties: Long?,
    )

    private class Patch(val name: String) {
        val artifacts = linkedMapOf<String, Any>()
        var moduleCountInApk = 0
        var moduleCountInAssets = 0
        val detected: Boolean get() = artifacts.isNotEmpty()
        val embedded: Boolean get() = moduleCountInApk > 0 || moduleCountInAssets > 0
        val configured: Boolean get() = listOf("manifestMetadata", "configInApk", "configInAssets").any(artifacts::containsKey)

        fun mark(key: String, found: Boolean) {
            if (found) artifacts[key] = true
        }
    }

    @Volatile private var framework: Framework? = null

    fun bind(apiVersion: Int?, name: String?, version: String?, versionCode: Long?, properties: Long?) {
        framework = Framework(apiVersion, name, version, versionCode, properties)
    }

    fun collect(context: Context): Map<String, Any> {
        val current = framework
        val appInfo = applicationInfo(context)
        val paths = linkedSetOf<String>().apply {
            fun addPath(path: String?) {
                if (!path.isNullOrBlank()) add(path)
            }
            addPath(runCatching { context.packageCodePath }.getOrNull())
            addPath(context.applicationInfo?.sourceDir)
            addPath(context.applicationInfo?.publicSourceDir)
            addPath(runCatching { context.packageResourcePath }.getOrNull())
            addPath(appInfo?.sourceDir)
            addPath(appInfo?.publicSourceDir)
        }
        val patches = listOf(Patch("lspatch"), Patch("npatch"))
        for (patch in patches) {
            patch.mark("manifestMetadata", context.applicationInfo?.metaData?.containsKey(patch.name) == true ||
                appInfo?.metaData?.containsKey(patch.name) == true)
            patch.mark("sourcePathHint", paths.any { path ->
                val normalized = path.replace('\\', '/').lowercase(Locale.ROOT)
                normalized.contains("/${patch.name}/") || normalized.contains("-${patch.name}ed.apk")
            })
        }
        var sourceChecked = false
        for (path in paths) {
            if (!path.endsWith(".apk", ignoreCase = true)) continue
            try {
                ZipFile(path).use { zip ->
                    sourceChecked = true
                    for (patch in patches) {
                        val prefix = "assets/${patch.name}/"
                        patch.mark("configInApk", zip.getEntry("${prefix}config.json") != null)
                        patch.mark("metaLoaderDexInApk", zip.getEntry("${prefix}metaloader.dex") != null)
                        patch.mark("originApkInApk", zip.getEntry("${prefix}origin.apk") != null)
                        if (patch.name == "npatch") {
                            patch.mark("loaderBinInApk", zip.getEntry("${prefix}loader.bin") != null)
                            patch.mark("providerDexInApk", zip.getEntry("${prefix}mtprovider.dex") != null)
                        } else {
                            patch.mark("loaderDexInApk", zip.getEntry("${prefix}loader.dex") != null)
                        }
                        val count = zip.entries().asSequence().count { entry ->
                            entry.name.startsWith("${prefix}modules/") && entry.name.endsWith(".apk", ignoreCase = true)
                        }
                        patch.moduleCountInApk += count
                    }
                }
            } catch (_: Exception) { }
        }
        for (patch in patches) {
            patch.mark("configInAssets", runCatching {
                context.assets.open("${patch.name}/config.json").use { true }
            }.getOrDefault(false))
            patch.moduleCountInAssets = runCatching {
                context.assets.list("${patch.name}/modules")?.count { it.endsWith(".apk", ignoreCase = true) } ?: 0
            }.getOrDefault(0)
            if (patch.moduleCountInApk > 0) patch.artifacts["embeddedModuleCountInApk"] = patch.moduleCountInApk
            if (patch.moduleCountInAssets > 0) patch.artifacts["embeddedModuleCountInAssets"] = patch.moduleCountInAssets
        }
        val lowerName = current?.name.orEmpty().lowercase(Locale.ROOT)
        val runtimeKind = when {
            patches[1].detected || lowerName.contains("npatch") -> "npatch"
            patches[0].detected || lowerName.contains("lspatch") -> "lspatch"
            containsKeyword(paths, listOf("fpa", "funpatch")) || lowerName.contains("fpa") -> "fpa-like"
            containsKeyword(paths, listOf("atom", "yuanzi")) || lowerName.contains("atom") -> "atom-like"
            lowerName.contains("lsposed") -> "lsposed"
            lowerName.contains("edxposed") -> "edxposed"
            lowerName.contains("xposed") -> "xposed"
            lowerName.contains("vector") -> "vector"
            lowerName.isBlank() || lowerName == "unknown" -> "unknown"
            else -> "xposed-compatible"
        }
        return linkedMapOf<String, Any>().apply {
            putIfUseful("runtimeKind", runtimeKind)
            putIfUseful("xposedApiVersion", current?.apiVersion)
            putIfUseful("frameworkName", current?.name)
            putIfUseful("frameworkVersion", current?.version)
            putIfUseful("frameworkVersionCode", current?.versionCode)
            putIfUseful("frameworkCapabilities", capabilities(current?.properties))
            patches.firstOrNull { it.name == runtimeKind }?.let { patch ->
                val originPath = paths.any { it.replace('\\', '/').contains("/cache/$runtimeKind/origin/", ignoreCase = true) }
                val mode = when {
                    patch.embedded || originPath -> "integrated"
                    patch.configured && sourceChecked -> "local"
                    else -> "unknown"
                }
                putIfUseful("patchMode", mode)
                putIfUseful("patchArtifacts", patch.artifacts)
            }
            putIfUseful("managerPackages", managerPackages(context, runtimeKind))
        }
    }

    private fun capabilities(properties: Long?): List<String> {
        if (properties == null) return emptyList()
        return buildList {
            if (properties and XposedInterface.PROP_CAP_SYSTEM != 0L) add("PROP_CAP_SYSTEM")
            if (properties and XposedInterface.PROP_CAP_REMOTE != 0L) add("PROP_CAP_REMOTE")
            if (properties and XposedInterface.PROP_RT_API_PROTECTION != 0L) add("PROP_RT_API_PROTECTION")
        }
    }

    private fun managerPackages(context: Context, runtimeKind: String): List<Map<String, Any>> {
        val candidates = when (runtimeKind) {
            "lsposed" -> listOf("org.lsposed.manager", "io.github.lsposed.manager")
            "lspatch" -> listOf("org.lsposed.lspatch")
            "npatch" -> listOf("top.nkbe.npatch", "org.lsposed.npatch")
            else -> emptyList()
        }
        return candidates.mapNotNull { packageName ->
            packageInfo(context, packageName)?.let { info ->
                linkedMapOf<String, Any>("packageName" to packageName).apply {
                    putIfUseful("versionName", info.versionName)
                    @Suppress("DEPRECATION")
                    val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else info.versionCode.toLong()
                    put("versionCode", code)
                }
            }
        }
    }

    private fun MutableMap<String, Any>.putIfUseful(key: String, value: Any?) {
        val useful = when (value) {
            null -> false
            is String -> value.isNotBlank() && value != "unknown" && value != "missing"
            is Map<*, *> -> value.isNotEmpty()
            is Collection<*> -> value.isNotEmpty()
            else -> true
        }
        if (useful && value != null) put(key, value)
    }

    private fun containsKeyword(paths: Iterable<String>, keywords: List<String>): Boolean = paths.any { path ->
        val lower = path.lowercase(Locale.ROOT)
        keywords.any(lower::contains)
    }

    private fun applicationInfo(context: Context): ApplicationInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getApplicationInfo(context.packageName,
                PackageManager.ApplicationInfoFlags.of(PackageManager.GET_META_DATA.toLong()))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getApplicationInfo(context.packageName, PackageManager.GET_META_DATA)
        }
    }.getOrNull()

    private fun packageInfo(context: Context, packageName: String): PackageInfo? = runCatching {
        if (Build.VERSION.SDK_INT >= 33) {
            context.packageManager.getPackageInfo(packageName, PackageManager.PackageInfoFlags.of(0L))
        } else {
            @Suppress("DEPRECATION")
            context.packageManager.getPackageInfo(packageName, 0)
        }
    }.getOrNull()
}
