package com.purequark.app.feature.download

import android.app.Activity
import android.os.Handler
import android.os.Looper
import com.purequark.app.feature.download.downloader.AbdmDownloader
import com.purequark.app.feature.download.downloader.GopeedDownloader
import com.purequark.app.ui.download.DownloadAssistDialog
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.Executors

/** Resolves detached records and opens the downloader's own confirmation screen. */
internal class DownloadTransfer(private val source: QuarkDownloadSource) {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { task ->
        Thread(task, "PureQuark-Download").apply { isDaemon = true }
    }

    fun start(activity: Activity, resolver: Any, files: List<JSONObject>, session: String,
              destination: DownloadAssistDialog.Destination,
              finish: (Boolean, String, String, Int) -> Unit) {
        require(destination != DownloadAssistDialog.Destination.NATIVE)
        val owner = WeakReference(activity)
        val progress = DownloadAssistDialog.progress(activity, files.size)
        worker.execute {
            try {
                val infos = files.map { source.resolve(resolver, it, session) }
                val gopeed = destination == DownloadAssistDialog.Destination.GOPEED
                // Validate the Binder budget before launching any external activity.
                if (gopeed) GopeedDownloader.shareText(infos) else AbdmDownloader.payload(infos)
                main.post {
                    try {
                        val host = checkNotNull(owner.get()?.takeUnless { it.isFinishing || it.isDestroyed })
                        if (gopeed) GopeedDownloader.open(host, infos) else AbdmDownloader.open(host, infos)
                        val name = if (gopeed) "Gopeed" else "ABDM"
                        finish(true, if (gopeed) "gopeed_opened" else "abdm_opened",
                            "已打开 $name，请确认后下载", infos.size)
                    } catch (_: Exception) {
                        finish(false, "downloader_unavailable", "无法打开下载器，请确认已安装并完成首次设置", 0)
                    }
                }
            } catch (error: Exception) {
                val message = if (error is GopeedDownloader.ImportFailure) error.message.orEmpty()
                else "获取或转交下载信息失败，请检查网络与账号状态"
                main.post { finish(false, "failed", message, 0) }
            } finally {
                main.post {
                    try { progress.dismiss() } catch (_: Exception) { /* Activity may have closed. */ }
                }
            }
        }
    }
}
