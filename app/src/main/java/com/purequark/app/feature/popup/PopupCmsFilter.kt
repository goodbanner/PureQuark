package com.purequark.app.feature.popup

import com.purequark.app.config.ModuleSettings
import org.json.JSONArray
import org.json.JSONObject

/** Filters a copy of one marketing CMS response, never the host's stored configuration. */
internal object PopupCmsFilter {
    const val RESOURCE = "cms_cloud_drive_activity_window"

    data class Result(val json: String, val removed: Int, val rules: Set<String>)

    fun filter(resource: String, original: String, settings: ModuleSettings.Snapshot): Result {
        val unchanged = Result(original, 0, emptySet())
        if (resource != RESOURCE || !settings.popupBlocking || original.length > 2_000_000) {
            return unchanged
        }
        val root = JSONObject(original)
        val items = root.optJSONArray("items") ?: return unchanged
        var removed = 0
        val rules = linkedSetOf<String>()
        for (index in 0 until items.length()) {
            val item = items.optJSONObject(index) ?: continue
            val content = item.optJSONArray("content") ?: continue
            val kept = JSONArray()
            for (position in 0 until content.length()) {
                val candidate = content.optJSONObject(position)
                val rule = candidate?.let(::ruleFor)
                if (rule != null && settings.blocks(rule)) {
                    removed++
                    rules += rule.key
                } else {
                    kept.put(content.get(position))
                }
            }
            item.put("content", kept)
        }
        return if (removed == 0) unchanged else Result(root.toString(), removed, rules)
    }

    private fun ruleFor(candidate: JSONObject): PopupRules.Rule? {
        val id = candidate.opt("id") as? String ?: return null
        // Exact business IDs verified against the copied CMS cache and poster images.
        // Dedicated switches take precedence even when the remaining-posters switch is on.
        if (id == "88vip") return PopupRules.Rule.DRIVE_HOME_UPGRADE
        if (id == "videostudy") return PopupRules.Rule.DRIVE_HOME_STUDY
        if (id.isEmpty() || candidate.opt("pack_icon") !is String) return null
        val type = when (val value = candidate.opt("id_type")) {
            null, JSONObject.NULL -> 0
            is String -> if (value.isBlank()) 0 else value.toIntOrNull() ?: return null
            is Int -> value
            else -> return null
        }
        return if (type == 2) PopupRules.Rule.DRIVE_HOME_OFFER else PopupRules.Rule.DRIVE_HOME_ACTIVITY
    }
}
