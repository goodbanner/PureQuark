package com.purequark.app.ui.extension

import com.purequark.app.feature.extension.model.ExtensionUiState
import com.purequark.app.feature.extension.permission.ExtensionPermissionPresentation
import com.purequark.app.feature.extension.runtime.ExtensionRuntime
import org.json.JSONArray
import org.json.JSONObject

/** A token-bound prompt transport, scoped to one trusted document; no global JS interface. */
internal object ExtensionManagerBridge {
    fun snapshot(state: ExtensionUiState): String = JSONObject().apply {
        put("loading", state.loading); put("developer", state.developerMode)
        put("error", state.error); put("runtimeAvailable", ExtensionRuntime.AVAILABLE)
        put("runtimeReason", ExtensionRuntime.UNAVAILABLE_REASON)
        put("extensions", JSONArray(state.extensions.map { record -> JSONObject().apply {
            put("id", record.id); put("name", record.name); put("version", record.version)
            put("description", record.description); put("bytes", record.bytes); put("icon", record.iconData)
            put("permissions", JSONArray(record.permissions)); put("hosts", JSONArray(record.hosts))
            put("permissionMessages", JSONArray(ExtensionPermissionPresentation.messages(record).map {
                JSONObject().put("message", it.message).put("submessages", JSONArray(it.submessages))
            }))
            put("enabled", record.enabled); put("userScriptsAllowed", record.userScriptsAllowed)
            put("canEnable", ExtensionRuntime.canEnable(state, record))
            put("pinned", record.pinned); put("hasOptions", record.options != null)
            put("access", record.access.name); put("siteLabel", ExtensionPermissionPresentation.siteLabel(record))
            put("sites", JSONArray(record.sites.toList()))
            put("views", JSONArray()) // Only actual runtime targets belong here.
            put("backgroundDeclarations", JSONArray(record.metadata?.backgrounds.orEmpty()))
            put("incognitoAllowed", record.metadata?.incognitoAllowed ?: true)
            put("hasMetadata", record.metadata != null)
            put("hasPackage", record.packageGeneration != null)
            put("source", when(record.install?.provider) { "chrome" -> "Chrome 应用商店"; "edge" -> "Microsoft Edge 加载项"; else -> "本地导入" })
            put("storeUrl", record.install?.detailUrl ?: "")
            put("pendingApproval",record.install?.pendingApproval == true)
            put("updateError",record.install?.updateError)
            put("lastUpdateCheck",record.install?.lastCheck ?: 0)
            put("homepage", record.metadata?.homepage)
        } }))
    }.toString()
}
