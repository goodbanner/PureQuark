package com.purequark.app.config

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.purequark.app.feature.popup.PopupRules
import com.purequark.app.feature.theme.ThemeMode

/** Only Quark owns the live settings; the launcher app is a read-only preview. */
internal class ModuleSettings private constructor(private val preferences: SharedPreferences) {
    data class Snapshot(
        val popupBlocking: Boolean = false,
        val enabledPopupRules: Set<String> = emptySet(),
        val detailedLogging: Boolean = false,
        val tabletIdentity: Boolean = false,
        val videoOptions: Boolean = false,
        val skipVideoGuide: Boolean = false,
        val bilingualSubtitles: Boolean = false,
        val downloadEnhance: Boolean = false,
        val themeMode: ThemeMode = ThemeMode.SYSTEM,
        val themeLocking: Boolean = false,
    ) {
        fun blocks(rule: PopupRules.Rule): Boolean = popupBlocking && rule.key in enabledPopupRules
    }

    fun snapshot(): Snapshot = Snapshot(
        popupBlocking = readBoolean(KEY_POPUP_BLOCKING),
        enabledPopupRules = PopupRules.keys.filterTo(linkedSetOf(), ::readPopupOption),
        detailedLogging = readDetailedLogging(),
        tabletIdentity = readBoolean(KEY_TABLET_IDENTITY),
        videoOptions = readBoolean(KEY_VIDEO_OPTIONS),
        skipVideoGuide = readBoolean(KEY_SKIP_VIDEO_GUIDE),
        bilingualSubtitles = readBoolean(KEY_BILINGUAL_SUBTITLES),
        downloadEnhance = readBoolean(KEY_DOWNLOAD_ENHANCE),
        themeMode = readThemeMode(),
        themeLocking = readThemeLocking(),
    )

    private fun readDetailedLogging(): Boolean =
        if (preferences.contains(KEY_DETAILED_LOGGING)) readBoolean(KEY_DETAILED_LOGGING)
        else readBoolean(LEGACY_POPUP_LOGGING) || readBoolean(LEGACY_VIDEO_LOGGING)

    fun migrateDetailedLogging(): Boolean =
        if (!preferences.contains(KEY_DETAILED_LOGGING) &&
            (preferences.contains(LEGACY_POPUP_LOGGING) || preferences.contains(LEGACY_VIDEO_LOGGING))) {
            setValues(mapOf(KEY_DETAILED_LOGGING to readDetailedLogging()))
        } else true

    /** Fully resolved user values; inherited/legacy defaults become explicit in backups. */
    fun exportValues(): Map<String, Any> = buildMap {
        ALL_KEYS.forEach { key ->
            put(key, when (key) {
                KEY_THEME_MODE -> readThemeMode().value
                KEY_THEME_ENABLED -> readThemeLocking()
                KEY_DETAILED_LOGGING -> readDetailedLogging()
                in PopupRules.keys -> readPopupOption(key)
                else -> readBoolean(key)
            })
        }
    }

    fun listen(onChanged: () -> Unit): () -> Unit {
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, _ -> onChanged() }
        preferences.registerOnSharedPreferenceChangeListener(listener)
        return { preferences.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    /** Replace user settings only. Cache/profile preferences belong to other files. */
    @SuppressLint("ApplySharedPref", "UseKtx")
    fun replace(values: Map<String, Any>): Boolean {
        require(values.keys.all { it in ALL_KEYS })
        require(values.all { (key, value) ->
            validValue(key, value)
        })
        val previous = preferences.all.toMap()
        return try {
            val editor = preferences.edit().clear()
            values.forEach { (key, value) ->
                if (value is Boolean) editor.putBoolean(key, value) else editor.putString(key, value as String)
            }
            // An empty/reset preference file must never inherit legacy diagnostics again.
            if (KEY_DETAILED_LOGGING !in values) editor.putBoolean(KEY_DETAILED_LOGGING, false)
            if (editor.commit()) true else {
                restoreAll(previous)
                false
            }
        } catch (_: RuntimeException) {
            restoreAll(previous)
            false
        }
    }

    private fun restoreAll(values: Map<String, *>) {
        try {
            preferences.edit(commit = true) {
                clear()
                values.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        is Int -> putInt(key, value)
                        is Long -> putLong(key, value)
                        is Float -> putFloat(key, value)
                        is Set<*> -> putStringSet(key, value.filterIsInstance<String>().toSet())
                    }
                }
            }
        } catch (_: RuntimeException) {
            // Caller reports failure; never claim that a failed replacement was saved.
        }
    }

    private fun readThemeMode(): ThemeMode = try {
        ThemeMode.fromValue(preferences.getString(KEY_THEME_MODE, null))
    } catch (_: ClassCastException) {
        ThemeMode.SYSTEM
    }

    private fun readThemeLocking(): Boolean {
        if (preferences.contains(KEY_THEME_ENABLED)) return readBoolean(KEY_THEME_ENABLED)
        // Before the switch existed, a saved system/light/dark mode meant enabled.
        // Legacy "off", missing and invalid values must remain disabled.
        val stored = try {
            preferences.getString(KEY_THEME_MODE, null)
        } catch (_: ClassCastException) {
            null
        }
        return ThemeMode.entries.any { it.value == stored }
    }

    fun setThemeLocking(enabled: Boolean): Boolean = setValues(mapOf(KEY_THEME_ENABLED to enabled))

    fun setThemeMode(mode: ThemeMode): Boolean = setValues(mapOf(KEY_THEME_MODE to mode.value))

    private fun readBoolean(key: String): Boolean = try {
        preferences.getBoolean(key, false)
    } catch (_: ClassCastException) {
        false
    }

    private fun readPopupOption(key: String): Boolean {
        // Until explicitly saved, the two split-off posters inherit their former
        // broad switch. New installations still default to false. Explicit false wins.
        if (!preferences.contains(key) && key in setOf(
                PopupRules.Rule.DRIVE_HOME_UPGRADE.key, PopupRules.Rule.DRIVE_HOME_STUDY.key,
            )
        ) return readBoolean(PopupRules.Rule.DRIVE_HOME_ACTIVITY.key)
        return readBoolean(key)
    }

    fun setEnabled(key: String, enabled: Boolean): Boolean = setValues(mapOf(key to enabled))

    /** One commit for an individual popup or all registered popups; no future/unknown rules. */
    fun setPopupOptions(keys: Set<String>, enabled: Boolean): Boolean {
        require(keys.isNotEmpty() && PopupRules.keys.containsAll(keys))
        val values = keys.associateWith { enabled }.toMutableMap()
        // Freeze inherited values before changing the old broad switch, so later
        // edits to "other posters" cannot silently toggle either dedicated switch.
        for (rule in listOf(PopupRules.Rule.DRIVE_HOME_UPGRADE, PopupRules.Rule.DRIVE_HOME_STUDY)) {
            if (rule.key !in values && !preferences.contains(rule.key)) {
                values[rule.key] = readPopupOption(rule.key)
            }
        }
        if (PopupRules.keys.all { values[it] ?: readPopupOption(it) }) {
            values[KEY_POPUP_BLOCKING] = true
        }
        return setValues(values)
    }

    /** Confirm persistence before showing success; restore every value on a failed batch. */
    // KTX edit(commit = true) discards the Boolean result needed for failure handling.
    @SuppressLint("ApplySharedPref", "UseKtx")
    private fun setValues(values: Map<String, Any>): Boolean {
        require(values.all { (key, value) ->
            key in ALL_KEYS && validValue(key, value)
        })
        val pending = values.toMutableMap()
        if (KEY_THEME_MODE in values && !preferences.contains(KEY_THEME_ENABLED)) {
            // Selecting a mode while disabled must not implicitly enable the feature.
            pending.putIfAbsent(KEY_THEME_ENABLED, readThemeLocking())
        }
        val stored = preferences.all
        val affected = pending.keys + if (KEY_DETAILED_LOGGING in values)
            setOf(LEGACY_POPUP_LOGGING, LEGACY_VIDEO_LOGGING) else emptySet()
        val previous = affected.associateWith { stored[it] }
        return try {
            val editor = preferences.edit()
            if (KEY_DETAILED_LOGGING in values) {
                editor.remove(LEGACY_POPUP_LOGGING).remove(LEGACY_VIDEO_LOGGING)
            }
            pending.forEach { (key, value) ->
                when (value) {
                    is Boolean -> editor.putBoolean(key, value)
                    is String -> editor.putString(key, value)
                    else -> error("Unsupported preference value")
                }
            }
            if (editor.commit()) {
                true
            } else {
                restore(previous)
                false
            }
        } catch (_: RuntimeException) {
            restore(previous)
            false
        }
    }

    private fun restore(previous: Map<String, Any?>) {
        try {
            preferences.edit(commit = true) {
                previous.forEach { (key, value) ->
                    when (value) {
                        is Boolean -> putBoolean(key, value)
                        is String -> putString(key, value)
                        else -> remove(key)
                    }
                }
            }
        } catch (_: RuntimeException) {
            // The UI still reports failure; never report a failed write as saved.
        }
    }

    companion object {
        const val KEY_THEME_MODE = "extension.theme.mode"
        const val KEY_THEME_ENABLED = "extension.theme.enabled"
        const val KEY_POPUP_BLOCKING = "content.popup.enabled"
        const val KEY_DETAILED_LOGGING = "debug.detailed_logging"
        private const val LEGACY_POPUP_LOGGING = "diagnostics.popup.discovery"
        const val KEY_TABLET_IDENTITY = "extension.drive.tablet_identity"
        const val KEY_VIDEO_OPTIONS = "extension.video.options"
        const val KEY_SKIP_VIDEO_GUIDE = "extension.video.skip_guide"
        const val KEY_BILINGUAL_SUBTITLES = "extension.video.bilingual_subtitles"
        const val KEY_DOWNLOAD_ENHANCE = "extension.download.enabled"
        private const val LEGACY_VIDEO_LOGGING = "diagnostics.video.playback"
        private val OTHER_KEYS = setOf(
            KEY_POPUP_BLOCKING, KEY_DETAILED_LOGGING, KEY_TABLET_IDENTITY,
            KEY_VIDEO_OPTIONS, KEY_SKIP_VIDEO_GUIDE, KEY_BILINGUAL_SUBTITLES,
            KEY_THEME_ENABLED, KEY_DOWNLOAD_ENHANCE,
        )
        val STRING_KEYS = setOf(KEY_THEME_MODE)
        val ALL_KEYS: Set<String> = PopupRules.keys + OTHER_KEYS + STRING_KEYS
        fun validValue(key: String, value: Any): Boolean = when (key) {
            KEY_THEME_MODE -> value is String && ThemeMode.entries.any { it.value == value }
            else -> value is Boolean
        }
        private const val FILE = "purequark_settings"
        private const val HOST = "com.quark.browser"

        fun fromHost(context: Context): ModuleSettings {
            val host = context.applicationContext ?: context
            require(host.packageName == HOST) { "Live settings require the Quark context" }
            return ModuleSettings(host.getSharedPreferences(FILE, Context.MODE_PRIVATE))
        }
    }
}
