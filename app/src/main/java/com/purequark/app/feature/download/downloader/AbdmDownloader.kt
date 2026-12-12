package com.purequark.app.feature.download.downloader

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import com.purequark.app.feature.download.DownloadInfo
import org.json.JSONArray
import org.json.JSONObject

internal object AbdmDownloader {
    fun payload(files: List<DownloadInfo>): String {
        require(files.isNotEmpty())
        val credentials = files.map { file ->
            JSONObject().put("type", "http").put("link", file.url)
                .put("headers", JSONObject(file.headers))
                .put("userAgent", file.headers["User-Agent"])
                .put("downloadPage", file.headers["Referer"])
        }
        // Android's public credential schema has no filename field.
        val result = if (credentials.size == 1) credentials.single().toString() else JSONArray(credentials).toString()
        require(result.toByteArray(Charsets.UTF_8).size <= 256 * 1024) { "任务过多，请分批转交 ABDM" }
        return result
    }

    fun open(activity: Activity, files: List<DownloadInfo>) {
        val intent = Intent(Intent.ACTION_SEND).apply {
            component = ComponentName("com.abdownloadmanager",
                "com.abdownloadmanager.android.pages.add.AddDownloadActivity")
            type = "text/plain"
            putExtra(Intent.EXTRA_TEXT, payload(files))
        }
        // Explicit component: do not broadcast authenticated credentials to a chooser.
        activity.startActivity(intent)
    }
}
