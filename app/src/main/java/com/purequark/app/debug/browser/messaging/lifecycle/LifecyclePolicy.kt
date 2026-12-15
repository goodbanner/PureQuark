package com.purequark.app.debug.browser.messaging.lifecycle

import com.purequark.app.debug.browser.messaging.MessageProbePolicy
import org.json.JSONObject

/** Fixture credentials attest possession only; never native frame/world identity. */
internal class LifecyclePolicy(val token: String, val port: Int) {
    val capabilities = PATHS.associateWith { MessageProbePolicy.random() }
    fun url(path: String): String = "http://${if (path in setOf("cross", "dynamic")) "localhost" else "127.0.0.1"}:$port/$token/$path"
    fun role(path: String): String = path.removeSuffix("_next")
    fun authenticate(data: JSONObject): String {
        if (data.optString("channel") != token) return "channel"
        val path = data.optString("path")
        if (capabilities[path] != data.optString("capability")) return "capability"
        if (data.optString("role") != role(path)) return "role"
        if (!ID.matches(data.optString("document")) || !ID.matches(data.optString("request"))) return "shape"
        return "valid"
    }
    companion object {
        val PATHS = setOf("top", "same", "same_next", "cross", "cross_next", "dynamic")
        val ROLES = setOf("top", "same", "cross", "dynamic")
        val CASES = listOf("normal_a", "normal_b", "normal_c", "timeout", "cancel", "held")
        val ID = Regex("[a-f0-9]{32}")
    }
}
