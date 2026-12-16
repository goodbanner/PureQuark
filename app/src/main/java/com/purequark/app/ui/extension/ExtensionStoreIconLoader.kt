package com.purequark.app.ui.extension

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.Looper
import android.widget.ImageView
import com.purequark.app.feature.extension.install.ExtensionPackageDownloader
import com.purequark.app.feature.extension.store.ExtensionStoreProviderId
import java.lang.ref.WeakReference
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** Optional store icon never delays consent or changes the manifest being approved. */
internal object ExtensionStoreIconLoader {
    private val main = Handler(Looper.getMainLooper())
    private val worker = ThreadPoolExecutor(0, 2, 30, TimeUnit.SECONDS, ArrayBlockingQueue(8),
        { task -> Thread(task, "PureQuark-StoreIcons").apply { isDaemon = true } }, ThreadPoolExecutor.DiscardPolicy())

    fun bind(view: ImageView, url: String, provider: ExtensionStoreProviderId) {
        if (runCatching { ExtensionPackageDownloader.validateIconUrl(url, provider) }.isFailure) return
        val reference = WeakReference(view)
        val marker = Any()
        view.tag = marker
        worker.execute {
            val bitmap = runCatching {
                val bytes = ExtensionPackageDownloader().fetchIcon(url, provider)
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
                require(bounds.outWidth in 1..4096 && bounds.outHeight in 1..4096)
                val options = BitmapFactory.Options().apply {
                    inScaled = false
                    inSampleSize = 1
                    while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize > 192) inSampleSize *= 2
                }
                BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)?.apply { density = Bitmap.DENSITY_NONE }
            }.getOrNull() ?: return@execute
            main.post { reference.get()?.takeIf { it.tag === marker && it.isAttachedToWindow }?.setImageBitmap(bitmap) }
        }
    }
}
