package com.purequark.app.feature.video.subtitle.runtime

import androidx.annotation.Keep
import com.purequark.app.compat.ModuleNativeLibrary

/** JNI receiver stays in the same module ClassLoader as ModuleNativeLibrary. */
@Keep
internal object SubtitlePacketNative {
    fun requireLoaded() {
        check(ModuleNativeLibrary.isLoaded("libpurequark_subtitle_probe.so")) { "Subtitle native runtime has not been prepared" }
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
