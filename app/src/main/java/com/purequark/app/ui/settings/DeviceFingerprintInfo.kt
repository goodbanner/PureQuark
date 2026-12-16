package com.purequark.app.ui.settings

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.content.pm.PackageInfo
import android.os.Build
import android.os.Process
import android.provider.Settings
import com.purequark.app.feature.device.QuarkDeviceIdentifiers
import com.purequark.app.hook.runtime.FrameworkRuntimeInfo
import java.io.File
import org.json.JSONObject

internal object DeviceFingerprintInfo {
    @SuppressLint("HardwareIds")
    private fun identifiers(context: Context): Map<String, String> {
        val host = QuarkDeviceIdentifiers.read(context)
        val androidId: String? = runCatching {
            Settings.Secure.getString(context.contentResolver, Settings.Secure.ANDROID_ID)
        }.getOrNull()
        return linkedMapOf(
            "UTDID" to (host["UTDID"] ?: "未知"),
            "Android ID" to (androidId?.takeIf { it.isNotBlank() } ?: "未知"),
            "OAID" to (host["OAID"] ?: "未知"),
        )
    }

    fun sensitiveSummary(context: Context): String = identifiers(context).entries.joinToString("\n") { (name, value) ->
        "$name: $value"
    }

    fun json(context: Context, includeSensitive: Boolean): String {
        val versions = SettingsAboutInfo.versions(context)
        val runtime = JSONObject().apply {
            put("hostPackageName", SettingsAboutInfo.HOST_PACKAGE)
            put("hostVersionName", versions.host?.versionName ?: "未知")
            put("hostVersionCode", versions.host?.code())
            put("modulePackageName", versions.module?.packageName ?: "com.purequark.app")
            put("moduleVersionName", versions.module?.versionName ?: "未知")
            put("moduleVersionCode", versions.module?.code())
            put("moduleDebug", versions.moduleDebug)
            put("androidSdk", Build.VERSION.SDK_INT)
            put("processName", processName(context))
            put("pid", Process.myPid())
            put("lastRuntimeUpdateTime", System.currentTimeMillis())
            put("frameworkEnvironment", JSONObject(FrameworkRuntimeInfo.collect(context)))
        }
        return JSONObject().apply {
            put("runtimeEnvironment", runtime)
            if (includeSensitive) put("hiddenDeviceFingerprint", JSONObject().apply {
                put("deviceFingerprint", JSONObject(identifiers(context)))
                put("currentDeviceInfo", JSONObject().apply {
                    put("Android Release", Build.VERSION.RELEASE)
                    put("Android SDK", Build.VERSION.SDK_INT)
                    put("Security Patch", Build.VERSION.SECURITY_PATCH)
                    put("Build Fingerprint", Build.FINGERPRINT)
                    put("Brand", Build.BRAND)
                    put("Manufacturer", Build.MANUFACTURER)
                    put("Model", Build.MODEL)
                    put("Device", Build.DEVICE)
                    put("Product", Build.PRODUCT)
                    put("Hardware", Build.HARDWARE)
                    put("Supported ABIs", org.json.JSONArray(Build.SUPPORTED_ABIS.toList()))
                })
            })
        }.toString(2)
    }

    private fun processName(context: Context): String = runCatching {
        if (Build.VERSION.SDK_INT >= 28) Application.getProcessName()
        else File("/proc/self/cmdline").inputStream().bufferedReader().use { it.readText().substringBefore('\u0000').trim() }
    }.getOrNull()?.takeIf { it.isNotBlank() } ?: context.packageName

    @Suppress("DEPRECATION")
    private fun PackageInfo.code(): Long = if (Build.VERSION.SDK_INT >= 28) longVersionCode else versionCode.toLong()
}
