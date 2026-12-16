package com.purequark.app.feature.extension.install

import com.purequark.app.feature.extension.model.ExtensionRecord
import org.json.JSONObject

/** Conservative permission comparison: a new declaration always requires fresh consent. */
internal object ExtensionInstallPolicy {
    const val ENGINE_VERSION = "144.0.7559.86"

    fun validate(manifest: JSONObject) {
        check(manifest.optInt("manifest_version") in 2..3) { "不支持此扩展配置版本" }
        ExtensionVersion.parse(manifest.getString("version"))
        val minimum = manifest.optString("minimum_chrome_version")
        check(minimum.isEmpty() || ExtensionVersion.parse(minimum) <= ExtensionVersion.parse(ENGINE_VERSION)) {
            "此扩展需要 Chromium $minimum，当前内核为 $ENGINE_VERSION"
        }
        check(manifest.optString("type") != "theme" && !manifest.has("theme") && !manifest.has("app")) { "暂不支持主题和应用安装" }
    }

    fun increased(previous: ExtensionRecord, next: ExtensionRecord): Boolean =
        !previous.permissions.containsAll(next.permissions) || !previous.hosts.containsAll(next.hosts)

    fun validateRuntime(manifest: JSONObject) {
        validate(manifest)
        check(manifest.optInt("manifest_version") == 3 && manifest.optJSONObject("background")?.optString("type") != "module") {
            "当前兼容层仅能运行 MV3 经典后台扩展，尚不支持此扩展的后台类型"
        }
    }

    fun replacement(previous: ExtensionRecord?, next: ExtensionRecord): ExtensionRecord {
        if(previous == null) return next
        val pending = increased(previous,next) || previous.install?.pendingApproval == true
        return next.copy(pinned=previous.pinned,access=previous.access,sites=previous.sites,
            enabled=previous.enabled && !pending,userScriptsAllowed=previous.userScriptsAllowed,
            install=next.install?.copy(pendingApproval=pending,event="update",previousVersion=previous.version))
    }

    fun matchesApproval(approved: JSONObject, actual: JSONObject): Boolean {
        // Ignore presentation/localization, but bind version, identity and every execution/permission declaration.
        val ignored = setOf("name", "short_name", "description", "icons", "default_locale", "key", "update_url")
        fun canonical(value: Any?, root: Boolean = false): String = when (value) {
            is JSONObject -> value.keys().asSequence().filterNot { root && it in ignored }.sorted()
                .joinToString(prefix = "{", postfix = "}") { "${JSONObject.quote(it)}:${canonical(value.get(it))}" }
            is org.json.JSONArray -> (0 until value.length()).joinToString(prefix = "[", postfix = "]") { canonical(value.get(it)) }
            is String -> JSONObject.quote(value)
            else -> value?.toString() ?: "null"
        }
        return canonical(approved,true) == canonical(actual,true)
    }
}
