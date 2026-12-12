package com.purequark.app.feature.download

import android.content.Context
import android.webkit.WebSettings
import com.purequark.app.compat.DownloadTargets
import org.json.JSONObject

internal class QuarkDownloadSource(context: Context, private val targets: DownloadTargets.Targets) {
    private class ResponseCheck(val fid: String, var url: String? = null)
    private val checking = ThreadLocal<ResponseCheck>()
    private val cachePath = context.cacheDir.absolutePath
    // An explicit Android WebView UA, not a claim about Quark's native downloader UA.
    private val userAgent = WebSettings.getDefaultUserAgent(context)
    private val record = targets.createRecord.returnType
    private val cookie = record.getMethod("getCookie")
    private val referer = record.getMethod("getReferer")
    private val url = record.getMethod("getUrl")
    private val name = record.getMethod("getFileName")
    private val size = record.getMethod("getTotalSize")
    private val initializer = targets.initialize.declaringClass.getDeclaredConstructor().newInstance()

    /** Invoked on the serial worker. No queue, local download or fabricated record IDs. */
    fun resolve(resolver: Any, file: JSONObject, session: String): DownloadInfo {
        val copy = JSONObject(file.toString())
        require(!copy.optBoolean("is_group")) { "请展开文件夹后选择文件" }
        val pending = targets.createRecord.invoke(resolver, copy, cachePath, session)
        val expected = ResponseCheck(copy.getString("fid"))
        checking.set(expected)
        try {
            targets.initialize.invoke(initializer, pending)
        } finally {
            checking.remove()
        }
        val resolvedUrl = url.invoke(pending) as? String ?: ""
        check(!expected.url.isNullOrBlank() && expected.url == resolvedUrl) { "下载结果未对应所选文件" }
        val headers = linkedMapOf<String, String>()
        val authCookie = cookie.invoke(pending) as? String
        val authReferer = referer.invoke(pending) as? String
        check(!authCookie.isNullOrBlank() && !authReferer.isNullOrBlank() && userAgent.isNotBlank()) {
            "未取得下载请求头"
        }
        headers["Cookie"] = authCookie
        headers["Referer"] = authReferer
        headers["User-Agent"] = userAgent
        return DownloadInfo(name.invoke(pending) as? String ?: "", resolvedUrl,
            headers, (size.invoke(pending) as? Number)?.toLong() ?: -1)
    }

    /** Observe the already decoded response; do not read the HTTP stream a second time. */
    fun observeResponse(http: Int, body: String?) {
        val expected = checking.get() ?: return
        expected.url = verifiedUrl(expected.fid, http, body)
    }

    companion object {
        fun verifiedUrl(fid: String, http: Int, body: String?): String? {
            if (http != 200 || body == null || body.length > 1024 * 1024) return null
            return try {
                val response = JSONObject(body)
                if (response.optInt("code", -1) != 0) return null
                val data = response.optJSONArray("data") ?: return null
                if (data.length() > 1000) return null
                val matches = (0 until data.length()).mapNotNull { data.optJSONObject(it) }
                    .filter { it.optString("fid") == fid }
                if (matches.size == 1) matches.single().optString("download_url").takeIf { it.isNotBlank() } else null
            } catch (_: Exception) { null }
        }

    }
}
