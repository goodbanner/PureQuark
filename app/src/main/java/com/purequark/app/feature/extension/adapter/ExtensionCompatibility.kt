package com.purequark.app.feature.extension.adapter

import org.json.JSONObject

/** Optional protocol readiness belongs to the extension adapter, not the generic worker host. */
internal object ExtensionCompatibility {
    fun readinessMessage(id: String): JSONObject? = if (id in setOf(
        "gcalenpjmijncebpfijmoaglllgpjagf", "dhdgffkkebhmkfjojejmpbldmpobfkfo")) JSONObject().put("method", "ping") else null
}
