package com.purequark.app.feature.browser.store

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.net.URI

/** Protocol parsing is separate from admission: page-supplied data never establishes ownership. */
internal object BrowserStoreBridge {
    const val PREFIX = "PureQuarkStore:"
    const val MAX_QUEUE_BYTES = 4 * 1024 * 1024
    val origins = linkedMapOf(
        "chrome" to "https://chromewebstore.google.com",
        "edge" to "https://microsoftedge.microsoft.com",
    )
    data class Request(val id: Int, val operation: String, val args: JSONArray)
    data class Queue(val document: String, val url: String, val requests: List<Request>)

    fun origin(url: String): String? = runCatching {
        val uri = URI(url)
        if (uri.scheme != "https" || uri.rawUserInfo != null || uri.port !in setOf(-1, 443)) return null
        val origin = "https://${uri.host}"
        origin.takeIf { it in origins.values }
    }.getOrNull()

    fun sameDocumentUrl(first: String, second: String): Boolean =
        origin(first) != null && origin(first) == origin(second) &&
                first.substringBefore('#') == second.substringBefore('#')

    fun queue(raw: String?, store: String): Queue? = runCatching {
        if (raw.isNullOrEmpty() || raw.length > MAX_QUEUE_BYTES) return null
        val value = when (val decoded = JSONTokener(raw).nextValue()) {
            is JSONObject -> decoded
            is String -> JSONObject(decoded)
            else -> return null
        }
        val document = value.getString("document")
        if (!document.matches(Regex("[a-f0-9]{32}")) || !value.getBoolean("top")) return null
        val url = value.getString("url")
        if (origin(url) != origins[store]) return null
        val input = value.getJSONArray("requests")
        if (input.length() > 64) return null
        val ids = HashSet<Int>()
        val requests = (0 until input.length()).map { index ->
            val request = input.getJSONObject(index)
            val number = request.get("id") as? Number ?: return null
            val id = number.toInt()
            if (id <= 0 || number.toDouble() != id.toDouble() || !ids.add(id) ||
                request.getInt("v") != 1 || request.getString("document") != document ||
                request.getString("store") != store) return null
            val op = request.getString("op")
            if (!op.matches(Regex("[A-Za-z][A-Za-z0-9.]{0,95}"))) return null
            val args = request.getJSONArray("args")
            if (args.length() > 8 || request.toString().length > 1024 * 1024) return null
            Request(id, op, args)
        }
        Queue(document, url, requests)
    }.getOrNull()

    fun drain(token: String): String =
        "(()=>{if(window!==top)return null;const drain=globalThis.__PQ_STORE_DRAIN;return typeof drain==='function'?drain(${JSONObject.quote(token)}):null;})()"

    fun receive(token: String, document: String, url: String, envelope: JSONObject): String {
        val payload = JSONObject(envelope.toString()).put("document", document)
        return "(()=>{if(window!==top||location.href.split('#')[0]!==${JSONObject.quote(url.substringBefore('#'))})return;" +
                "globalThis.__PQ_STORE_RECEIVE?.(${JSONObject.quote(token)},$payload);})()"
    }
}
