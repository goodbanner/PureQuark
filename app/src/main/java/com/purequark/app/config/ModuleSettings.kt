package com.purequark.app.config

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import androidx.core.content.edit
import com.purequark.app.feature.popup.PopupRules

/** Only Quark owns the live settings; the launcher app is a read-only preview. */
internal class ModuleSettings private constructor(private val preferences: SharedPreferences) {
    data class Snapshot(
        val popupBlocking: Boolean = false,
        val enabledPopupRules: Set<String> = emptySet(),
        val popupDiagnostics: Boolean = false,
        val tabletIdentity: Boolean = false,
        val videoOptions: Boolean = false,
        val skipVideoGuide: Boolean = false,
        val videoDiagnostics: Boolean = false,
    ) {
        fun blocks(rule: PopupRules.Rule): Boolean = popupBlocking && rule.key in enabledPopupRules
    }

    fun snapshot(): Snapshot = Snapshot(
        popupBlocking = readBoolean(KEY_POPUP_BLOCKING),
        enabledPopupRules = PopupRules.keys.filterTo(linkedSetOf(), ::readPopupOption),
        popupDiagnostics = readBoolean(KEY_POPUP_DIAGNOSTICS),
        tabletIdentity = readBoolean(KEY_TABLET_IDENTITY),
        videoOptions = readBoolean(KEY_VIDEO_OPTIONS),
        skipVideoGuide = readBoolean(KEY_SKIP_VIDEO_GUIDE),
        videoDiagnostics = readBoolean(KEY_VIDEO_DIAGNOSTICS),
    )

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
    private fun setValues(values: Map<String, Boolean>): Boolean {
        require(values.keys.all { it in PopupRules.keys || it in OTHER_KEYS })
        val stored = preferences.all
        val previous = values.keys.associateWith { stored[it] }
        return try {
            val editor = preferences.edit()
            values.forEach { (key, value) -> editor.putBoolean(key, value) }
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
                    if (value is Boolean) putBoolean(key, value) else remove(key)
                }
            }
        } catch (_: RuntimeException) {
            // The UI still reports failure; never report a failed write as saved.
        }
    }

    companion object {
        const val KEY_POPUP_BLOCKING = "content.popup.enabled"
        const val KEY_POPUP_DIAGNOSTICS = "diagnostics.popup.discovery"
        const val KEY_TABLET_IDENTITY = "extension.drive.tablet_identity"
        const val KEY_VIDEO_OPTIONS = "extension.video.options"
        const val KEY_SKIP_VIDEO_GUIDE = "extension.video.skip_guide"
        const val KEY_VIDEO_DIAGNOSTICS = "diagnostics.video.playback"
        private val OTHER_KEYS = setOf(
            KEY_POPUP_BLOCKING, KEY_POPUP_DIAGNOSTICS, KEY_TABLET_IDENTITY,
            KEY_VIDEO_OPTIONS, KEY_SKIP_VIDEO_GUIDE, KEY_VIDEO_DIAGNOSTICS,
        )
        private const val FILE = "purequark_settings"
        private const val HOST = "com.quark.browser"

        fun fromHost(context: Context): ModuleSettings {
            val host = context.applicationContext ?: context
            require(host.packageName == HOST) { "Live settings require the Quark context" }
            return ModuleSettings(host.getSharedPreferences(FILE, Context.MODE_PRIVATE))
        }
    }
}
