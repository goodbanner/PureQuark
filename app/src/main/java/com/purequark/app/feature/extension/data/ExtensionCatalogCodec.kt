package com.purequark.app.feature.extension.data

import com.purequark.app.feature.extension.model.ExtensionMetadata
import com.purequark.app.feature.extension.model.ExtensionInstallMetadata
import com.purequark.app.feature.extension.model.ExtensionRecord
import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.model.HostAccess
import org.json.JSONArray
import org.json.JSONObject

/** Missing run flags in old catalogs remain off until explicitly enabled. */
internal object ExtensionCatalogCodec {
    fun encode(value: ExtensionUiState): JSONObject = JSONObject().apply {
        put("schema", 5); put("menuPinned", value.menuPinned); put("developer", value.developerMode)
        put("blockedSites", JSONArray(value.blockedSites.toList()))
        put("extensions", JSONArray(value.extensions.map { record -> JSONObject().apply {
            put("id", record.id); put("name", record.name); put("version", record.version)
            put("description", record.description); put("bytes", record.bytes)
            put("permissions", JSONArray(record.permissions)); put("hosts", JSONArray(record.hosts))
            put("action", record.action); put("options", record.options); put("pinned", record.pinned)
            put("icon", record.iconData); put("access", record.access.name); put("sites", JSONArray(record.sites.toList()))
            put("enabled", record.enabled); put("userScriptsAllowed", record.userScriptsAllowed)
            put("source", record.source)
            put("packageGeneration", record.packageGeneration)
            record.install?.let { install -> put("install", JSONObject().apply {
                put("provider", install.provider); put("detailUrl", install.detailUrl)
                put("developerKeySha256", install.developerKeySha256); put("packageSha256", install.packageSha256)
                put("pendingApproval", install.pendingApproval); put("lastCheck", install.lastCheck)
                put("nextCheck", install.nextCheck); put("failures", install.failures); put("updateError", install.updateError)
                put("event", install.event); put("previousVersion", install.previousVersion)
            }) }
            record.metadata?.let { metadata -> put("metadata", JSONObject().apply {
                put("name", metadata.name); put("description", metadata.description); put("defaultLocale", metadata.defaultLocale)
                put("messages", JSONObject(metadata.messages.mapValues { JSONObject(it.value) }))
                put("backgrounds", JSONArray(metadata.backgrounds)); put("incognito", metadata.incognitoAllowed)
                put("homepage", metadata.homepage)
            }) }
        } }))
    }

    fun decode(json: JSONObject): ExtensionUiState {
        check(json.getInt("schema") in 1..5) { "未知扩展信息版本" }
        val records = json.getJSONArray("extensions")
        return ExtensionUiState(loading = false, menuPinned = json.optBoolean("menuPinned", true),
            developerMode = json.optBoolean("developer"), blockedSites = strings(json.optJSONArray("blockedSites")).toSet(),
            extensions = (0 until records.length()).map { index ->
                val item = records.getJSONObject(index)
                val metadata = item.optJSONObject("metadata")?.let { raw ->
                    val catalogs = raw.optJSONObject("messages")
                    ExtensionMetadata(raw.getString("name"), raw.optString("description"), raw.optString("defaultLocale"),
                        catalogs?.keys()?.asSequence()?.associateWith { language ->
                            val values = catalogs.getJSONObject(language)
                            values.keys().asSequence().associateWith { values.getString(it) }
                        }.orEmpty(), strings(raw.optJSONArray("backgrounds")), raw.optBoolean("incognito", true), optional(raw, "homepage"))
                }
                ExtensionRecord(item.getString("id"), item.getString("name"), item.getString("version"),
                    item.optString("description"), item.getLong("bytes"), strings(item.optJSONArray("permissions")),
                    strings(item.optJSONArray("hosts")).filterNot { it.startsWith("chrome://") },
                    optional(item, "action"), optional(item, "options"), optional(item, "icon"), item.optBoolean("pinned"),
                    HostAccess.valueOf(item.optString("access", HostAccess.ON_CLICK.name)), strings(item.optJSONArray("sites")).toSet(),
                    metadata, item.optString("source", "local"), optional(item, "packageGeneration")?.takeIf {
                        it.matches(Regex("[a-f0-9-]{36}"))
                    }, enabled = item.optBoolean("enabled"), userScriptsAllowed = item.optBoolean("userScriptsAllowed"),
                    install = item.optJSONObject("install")?.let { raw -> ExtensionInstallMetadata(
                        provider = optional(raw, "provider"), detailUrl = optional(raw, "detailUrl"),
                        developerKeySha256 = optional(raw, "developerKeySha256"), packageSha256 = optional(raw, "packageSha256"),
                        pendingApproval = raw.optBoolean("pendingApproval"), lastCheck = raw.optLong("lastCheck"),
                        nextCheck = raw.optLong("nextCheck"), failures = raw.optInt("failures").coerceIn(0, 20),
                        updateError = optional(raw, "updateError"), event = optional(raw, "event"), previousVersion = optional(raw, "previousVersion")) })
            })
    }
    private fun optional(json: JSONObject, name: String): String? =
        if (json.isNull(name)) null else json.optString(name).takeIf { it.isNotBlank() }
    private fun strings(array: JSONArray?): List<String> =
        if (array == null) emptyList() else (0 until array.length()).map { array.getString(it) }
}
