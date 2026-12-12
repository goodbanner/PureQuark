package com.purequark.app.feature.download.downloader

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import com.purequark.app.feature.download.DownloadInfo
import org.json.JSONObject
import java.net.URLEncoder
import java.util.Base64

internal object GopeedDownloader {
    class ImportFailure(message: String) : IllegalArgumentException(message)

    /** The native create window accepts URL lines with one shared header map. */
    fun payload(files: List<DownloadInfo>): JSONObject {
        require(files.isNotEmpty())
        val first = files.first()
        if (files.any { it.headers != first.headers }) {
            throw ImportFailure("这些文件的请求头不同，请分批转交 Gopeed")
        }
        val options = JSONObject()
        if (files.size == 1) {
            // Current Gopeed ignores opts.name in its form; retain the supported schema
            // for clients that honour it. Users can rename before confirming.
            options.put("name", first.name).put("size", first.size.coerceAtLeast(0))
        }
        return JSONObject().put("req", JSONObject()
            .put("url", files.joinToString("\n") { it.url })
            .put("extra", JSONObject().put("header", JSONObject(first.headers))))
            .put("opts", options)
    }

    fun shareText(files: List<DownloadInfo>): String {
        val encoded = Base64.getEncoder().encodeToString(payload(files).toString().toByteArray(Charsets.UTF_8))
        val text = "gopeed:///create?params=" + URLEncoder.encode(encoded, "UTF-8")
        if (text.toByteArray(Charsets.UTF_8).size > 256 * 1024) {
            throw ImportFailure("任务信息过多，请分批转交 Gopeed")
        }
        return text
    }

    fun open(activity: Activity, files: List<DownloadInfo>) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            component = ComponentName("com.gopeed.gopeed", "com.gopeed.gopeed.MainActivity")
            type = "text/plain"
            // Its share handler parses the supported /create URI from text.
            // Keep credentials out of Intent.data and system URI log lines.
            putExtra(Intent.EXTRA_TEXT, shareText(files))
        }
        activity.startActivity(intent)
    }
}
