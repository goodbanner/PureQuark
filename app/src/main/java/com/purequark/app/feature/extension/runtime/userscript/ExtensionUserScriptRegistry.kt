package com.purequark.app.feature.extension.runtime.userscript

import org.json.JSONArray
import org.json.JSONObject

/** Serialized by the session IO executor. An unsuccessful native commit never changes API state. */
internal class ExtensionUserScriptRegistry(
    private val readResource: (String) -> String?,
    private val commit: (JSONArray, JSONObject) -> Unit,
    private val report: (String) -> Unit = {},
) {
    private var scripts = linkedMapOf<String, JSONObject>()
    private var world = JSONObject().put("messaging", false)
    fun handle(method: String, argument: Any?): Any {
        val input = argument.takeUnless { it === JSONObject.NULL }
        if (method == "getScripts") {
            val ids = ids(input)
            return JSONArray(scripts.values.filter { ids == null || it.getString("id") in ids }.map { JSONObject(it.toString()) })
        }
        if (method == "getWorldConfigurations") return JSONArray().put(JSONObject(world.toString()))
        val next = LinkedHashMap(scripts)
        var nextWorld = JSONObject(world.toString())
        when (method) {
            "configureWorld" -> {
                val value = input as? JSONObject ?: error("Invalid world configuration")
                check(value.keys().asSequence().all { it in setOf("csp", "messaging", "worldId") }) { "Unsupported world configuration" }
                check(!value.has("worldId") || value.optString("worldId").isEmpty()) { "Named user script worlds are unavailable" }
                if (value.has("messaging")) { check(value.get("messaging") is Boolean); nextWorld.put("messaging", value.getBoolean("messaging")) }
                if (value.has("csp")) {
                    val policy = value.getString("csp")
                    check(policy in setOf("script-src 'self' 'unsafe-inline' *", "script-src 'self' 'unsafe-inline' 'unsafe-eval' *")) { "Unsupported user script CSP" }
                    nextWorld.put("csp", policy)
                }
            }
            "resetWorldConfiguration" -> { check(input == null || input is JSONObject && input.length() == 0); nextWorld = JSONObject().put("messaging", false) }
            "unregister" -> { val ids = ids(input); if (ids == null) next.clear() else ids.forEach(next::remove) }
            "register", "update" -> {
                val list = input as? JSONArray ?: error("Scripts must be an array")
                check(list.length() in 1..256) { "Invalid script batch size" }
                val seen = mutableSetOf<String>()
                for (index in 0 until list.length()) {
                    val value = JSONObject(list.getJSONObject(index).toString())
                    val id = value.getString("id")
                    check(id.isNotEmpty() && id.length <= 256 && !id.startsWith('_') && seen.add(id)) { "Invalid or duplicate script ID" }
                    check((id in next) == (method == "update")) { "Script ID already registered or missing for update" }
                    val merged = if (method == "update") JSONObject(next.getValue(id).toString()) else JSONObject()
                    value.keys().forEach { merged.put(it, value.get(it)) }
                    validate(merged)
                    next[id] = merged
                }
            }
            else -> error("Unsupported userScripts method")
        }
        check(next.size <= 256) { "Too many registered scripts" }
        val compiled = JSONArray(next.values.map { script ->
            JSONObject(script.toString()).apply {
                val list = getJSONArray("js")
                put("sources", JSONArray((0 until list.length()).map { index ->
                    val source = list.getJSONObject(index)
                    if (source.has("code")) source.getString("code") else readResource(source.getString("file")) ?: error("Script resource missing")
                }))
            }
        })
        check(compiled.toString().toByteArray().size <= 6 * 1024 * 1024) { "Registered script quota exceeded" }
        commit(compiled, nextWorld)
        scripts = next; world = nextWorld
        report("REGISTER method=$method count=${scripts.size} messaging=${world.optBoolean("messaging")} nativeAccepted=true")
        return JSONObject.NULL
    }
    private fun ids(argument: Any?): Set<String>? {
        if (argument == null) return null
        val filter = argument as? JSONObject ?: error("Invalid script filter")
        check(filter.keys().asSequence().all { it == "ids" }) { "Unsupported script filter" }
        if (!filter.has("ids")) return null
        val ids = filter.getJSONArray("ids"); check(ids.length() <= 256)
        return (0 until ids.length()).map { ids.getString(it) }.toSet()
    }
    private fun validate(value: JSONObject) {
        check(value.keys().asSequence().all { it in setOf("id", "js", "matches", "excludeMatches", "includeGlobs", "excludeGlobs", "allFrames", "runAt", "world", "worldId") }) { "Unsupported script option" }
        check(value.optString("world", "USER_SCRIPT") == "USER_SCRIPT") { "MAIN world is not available" }
        check(!value.has("worldId") || value.optString("worldId").isEmpty()) { "Named worlds are not available" }
        check(value.optString("runAt", "document_idle") in setOf("document_start", "document_end", "document_idle")) { "Invalid runAt" }
        if (value.has("allFrames")) check(value.get("allFrames") is Boolean)
        for (key in listOf("matches", "excludeMatches", "includeGlobs", "excludeGlobs")) {
            if (!value.has(key)) continue
            val list = value.getJSONArray(key); check(list.length() <= 256)
            for (index in 0 until list.length()) { val text = list.getString(index); check(text.length <= 4096); if (key.endsWith("Matches") || key == "matches") ExtensionScriptMatch.validate(text) }
        }
        check(value.getJSONArray("matches").length() > 0) { "Missing matches" }
        val sources = value.getJSONArray("js"); check(sources.length() in 1..32)
        for (index in 0 until sources.length()) {
            val source = sources.getJSONObject(index)
            check(source.length() == 1 && (source.has("code") || source.has("file"))) { "Script source requires code or file" }
            val name = if (source.has("code")) "code" else "file"
            check(source.get(name) is String && source.getString(name).length <= 2 * 1024 * 1024)
            if (name == "file") check(com.purequark.app.feature.extension.resource.ExtensionResourcePath.entry(source.getString(name)) != null)
        }
    }
}
