package com.purequark.app.feature.extension.runtime.userscript

import org.json.JSONObject
import org.json.JSONTokener

/** UC builds may return an object JSON directly or a JSON-encoded string. Never log raw replies. */
internal object ExtensionUserScriptReadback {
    fun decode(raw: String?): JSONObject? {
        if (raw == null) return null
        require(raw.length <= 2 * 1024 * 1024) { "Oversized isolated callback" }
        var value: Any? = raw
        repeat(2) {
            value = when (val current = value) {
                is JSONObject -> return current
                is String -> JSONTokener(current).nextValue()
                else -> if (current == null || current === JSONObject.NULL) return null else error("Invalid isolated callback format")
            }
        }
        return value as? JSONObject ?: if (value == null || value === JSONObject.NULL) null else error("Invalid isolated callback format")
    }
}
