package com.purequark.app.feature.extension.runtime.navigation

import com.purequark.app.feature.extension.runtime.userscript.ExtensionScriptMatch
import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.regex.Pattern

/** Atomic per-extension session rules. Only the explicitly supported main-frame subset is admitted. */
internal class ExtensionNavigationRules(private val hosts: List<String>) {
    private data class Rule(val json: JSONObject, val regex: Pattern)
    private var rules = linkedMapOf<Int, Rule>()
    @Synchronized fun handle(method: String, argument: JSONObject): Any = when (method) {
        "getSessionRules" -> JSONArray(rules.values.map { JSONObject(it.json.toString()) })
        "isRegexSupported" -> runCatching { compile(argument.getString("regex"), argument.optBoolean("isCaseSensitive")) }
            .fold({ JSONObject().put("isSupported", true) }, { JSONObject().put("isSupported", false).put("reason", "syntaxError") })
        "updateSessionRules" -> {
            val next = LinkedHashMap(rules)
            val removed = argument.optJSONArray("removeRuleIds") ?: JSONArray()
            repeat(removed.length()) { next.remove(removed.getInt(it)) }
            val added = argument.optJSONArray("addRules") ?: JSONArray()
            val ids = mutableSetOf<Int>()
            repeat(added.length()) { index ->
                val rule = JSONObject(added.getJSONObject(index).toString())
                val id = rule.getInt("id")
                check(id > 0 && ids.add(id) && id !in next && rule.optInt("priority", 1) > 0) { "Invalid rule id or priority" }
                check(rule.keys().asSequence().all { it in setOf("id", "priority", "action", "condition") })
                val condition = rule.getJSONObject("condition")
                check(condition.keys().asSequence().all { it in setOf("regexFilter", "isUrlFilterCaseSensitive", "resourceTypes", "requestMethods", "requestDomains", "excludedRequestDomains", "tabIds", "excludedTabIds") }) { "Unsupported navigation rule condition" }
                check(condition.getJSONArray("resourceTypes").toString() == "[\"main_frame\"]") { "Only main_frame rules are supported" }
                for (name in listOf("requestDomains", "excludedRequestDomains")) condition.optJSONArray(name)?.let { values ->
                    check(values.length() in 1..256)
                    repeat(values.length()) { check(values.getString(it).matches(Regex("[A-Za-z0-9.-]{1,253}"))) { "Invalid rule domain" } }
                }
                for (name in listOf("tabIds", "excludedTabIds")) condition.optJSONArray(name)?.let { values ->
                    check(values.length() in 1..256); repeat(values.length()) { check(values.getInt(it) >= -1) }
                }
                condition.optJSONArray("requestMethods")?.let { methods -> check((0 until methods.length()).all { methods.getString(it).lowercase() in setOf("get", "post", "head") }) }
                val action = rule.getJSONObject("action")
                check(action.keys().asSequence().all { it in setOf("type", "redirect") }) { "Unsupported navigation action fields" }
                check(action.optString("type") in setOf("redirect", "block", "allow")) { "Unsupported navigation rule action" }
                if (action.getString("type") == "redirect") {
                    val redirect = action.getJSONObject("redirect")
                    check(redirect.length() == 1 && (redirect.has("url") || redirect.has("regexSubstitution"))) { "Unsupported redirect" }
                }
                next[id] = Rule(rule, compile(condition.getString("regexFilter"), condition.optBoolean("isUrlFilterCaseSensitive")))
            }
            check(next.size <= 256) { "Session rule limit" }; rules = next
            JSONObject.NULL
        }
        else -> error("Unsupported navigation API")
    }
    @Synchronized fun decide(url: String, tab: Int, method: String): String? {
        if (url.length > 8192) return null
        if (hosts.none { ExtensionScriptMatch.matches(it, url) }) return null
        val host = runCatching { URI(url).host?.lowercase() }.getOrNull() ?: return null
        for (rule in rules.values.sortedWith(compareByDescending<Rule> { it.json.optInt("priority", 1) }
            .thenByDescending { when (it.json.getJSONObject("action").getString("type")) { "allow" -> 3; "block" -> 2; else -> 1 } }.thenBy { it.json.getInt("id") })) {
            val c = rule.json.getJSONObject("condition")
            fun includes(name: String, value: String): Boolean = c.optJSONArray(name)?.let { array -> (0 until array.length()).any { array.optString(it).equals(value, true) } } ?: true
            fun domain(name: String): Boolean = c.optJSONArray(name)?.let { array -> (0 until array.length()).any { val d = array.getString(it).lowercase(); host == d || host.endsWith(".$d") } } ?: false
            fun tabIn(name: String): Boolean = c.optJSONArray(name)?.let { array -> (0 until array.length()).any { array.getInt(it) == tab } } ?: false
            if (!includes("requestMethods", method) || c.has("requestDomains") && !domain("requestDomains") || domain("excludedRequestDomains") ||
                c.has("tabIds") && !tabIn("tabIds") || tabIn("excludedTabIds")) continue
            val match = rule.regex.matcher(BoundedInput(url))
            if (!runCatching { match.find() }.getOrDefault(false)) continue
            val action = rule.json.getJSONObject("action")
            when (action.getString("type")) {
                "allow" -> return null
                "block" -> return ""
                "redirect" -> {
                    val r = action.getJSONObject("redirect")
                    val target = if (r.has("url")) r.getString("url") else Regex("\\\\([0-9])").replace(r.getString("regexSubstitution")) { token ->
                        runCatching { match.group(token.groupValues[1].toInt()) ?: "" }.getOrDefault("")
                    }
                    if (hosts.any { ExtensionScriptMatch.matches(it, target) }) return target
                    error("Redirect target lacks host permission")
                }
            }
        }
        return null
    }
    private fun compile(value: String, caseSensitive: Boolean): Pattern {
        check(value.length in 1..2048 && !Regex("\\(\\?(?!:)").containsMatchIn(value) && !Regex("\\\\[1-9]").containsMatchIn(value) &&
            !Regex("[+*}][+*{]").containsMatchIn(value)) { "Unsupported regex syntax" }
        return Pattern.compile(value, if (caseSensitive) 0 else Pattern.CASE_INSENSITIVE)
    }
    /** Bounds Java's backtracking work on the UI thread without a detached timeout worker. */
    private class BoundedInput(private val value: String) : CharSequence {
        private var reads = 0
        override val length: Int get() = value.length
        override fun get(index: Int): Char { check(++reads <= 200000) { "Navigation regex work limit" }; return value[index] }
        override fun subSequence(startIndex: Int, endIndex: Int): CharSequence = value.subSequence(startIndex, endIndex)
        override fun toString(): String = value
    }
}
