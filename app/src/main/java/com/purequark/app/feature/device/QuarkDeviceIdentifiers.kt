package com.purequark.app.feature.device

import android.content.Context
import android.content.SharedPreferences
import java.io.File

internal object QuarkDeviceIdentifiers {
    @Volatile private var hostLoader: ClassLoader? = null

    fun bind(loader: ClassLoader) {
        hostLoader = loader
    }

    fun read(context: Context): Map<String, String?> {
        val preferences = preferences(context)
        fun value(key: String): String? = runCatching { preferences?.getString(key, null) }
            .getOrNull()?.trim()?.takeUnless { value ->
                value.isEmpty() || value in setOf("-1", "-2") || value.equals("unknown", ignoreCase = true) ||
                    value.equals("null", ignoreCase = true) || value.all { it == '0' || it == '-' } ||
                    value.all { it == 'f' || it == 'F' || it == '-' }
            }
        return linkedMapOf(
            "UTDID" to value("UBIUtdId"),
            "OAID" to (value("UBIOaid") ?: value("UBIOaidCache")),
        )
    }

    private fun preferences(context: Context): SharedPreferences? {
        if (context.packageName != "com.quark.browser") return null
        return runCatching {
            val type = Class.forName("com.efs.sdk.base.newsharedpreferences.SharedPreferencesUtils", false,
                hostLoader ?: context.classLoader)
            val file = type.getMethod("getNewSharedPrefsFile", Context::class.java, String::class.java)
                .invoke(null, context, "settings") as? File
            if (file?.isFile != true) return null
            type.getMethod("getSharedPreferences", Context::class.java, String::class.java)
                .invoke(null, context, "settings") as? SharedPreferences
        }.getOrNull()
    }
}
