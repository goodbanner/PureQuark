package com.purequark.app.feature.theme

internal enum class ThemeMode(val value: String, val title: String, val hostValue: Int) {
    SYSTEM("system", "跟随系统", 2),
    LIGHT("light", "强制浅色", 0),
    DARK("dark", "强制深色", 1);

    fun night(systemNight: Boolean): Boolean = when (this) {
        SYSTEM -> systemNight
        LIGHT -> false
        DARK -> true
    }

    companion object {
        // Old "off" and unset preferences use the first choice; enablement is separate.
        fun fromValue(value: String?): ThemeMode = entries.firstOrNull { it.value == value } ?: SYSTEM
    }
}
