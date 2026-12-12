package com.purequark.app.feature.video.subtitle.runtime

import android.annotation.SuppressLint
import androidx.annotation.Keep
import com.purequark.app.hook.ModuleMain
import java.io.File

/** Temporary native observer. Only the framework's installed module is loaded. */
@Keep
internal object SubtitlePacketNative {
    @Volatile private var loaded = false

    @SuppressLint("UnsafeDynamicallyLoadedCode") // Framework-owned module paths, as in DexLocator.
    @Synchronized fun load(module: ModuleMain) {
        if (loaded) return
        val info = module.moduleApplicationInfo
        val extracted = File(info.nativeLibraryDir, "libpurequark_subtitle_probe.so")
        if (extracted.isFile) System.load(extracted.absolutePath)
        else System.load("${info.sourceDir}!/lib/arm64-v8a/libpurequark_subtitle_probe.so")
        loaded = true
    }

    external fun prepare(fixture: String): String
    external fun arm(source: String, indexes: IntArray, codecs: Array<String>, selected: Int, secondary: Int): String
    external fun snapshot(stop: Boolean): String
    external fun drain(): ByteArray
    external fun previewOutput(enabled: Boolean)
    external fun requestSeek(): Long
    external fun epoch(): Long
    external fun resumeSeek(epoch: Long): Boolean
}
