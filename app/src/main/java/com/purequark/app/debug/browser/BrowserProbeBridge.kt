package com.purequark.app.debug.browser

import android.webkit.JavascriptInterface
import androidx.annotation.Keep
import org.json.JSONObject

/** Session-local reporting only; this bridge cannot navigate, fetch, or execute code. */
@Keep
class BrowserProbeBridge internal constructor(
    private val token: String,
    private val receive: (String, JSONObject) -> Unit,
    private val maxReports: Int = 80,
) {
    @Volatile private var enabled = true
    private var accepted = 0

    init { require(maxReports in 1..160) }

    @Keep
    @JavascriptInterface
    @Synchronized
    fun report(capability: String, stage: String, payload: String): String {
        if (!enabled || capability != token || stage !in STAGES || payload.length > 2048 || accepted >= maxReports) {
            return "rejected"
        }
        val data = try { JSONObject(payload) } catch (_: Exception) { return "invalid" }
        accepted++
        receive(stage, data)
        return "ack:$stage"
    }

    fun close() { enabled = false }

    private companion object {
        val STAGES = setOf("page_first", "page_ready", "all_frame", "bridge_ack", "page_error")
    }
}
