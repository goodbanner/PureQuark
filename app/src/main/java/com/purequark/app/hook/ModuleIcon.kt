package com.purequark.app.hook

import android.content.Context
import android.content.pm.ApplicationInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.util.Base64
import androidx.core.graphics.createBitmap
import com.purequark.app.R
import java.io.ByteArrayOutputStream
import kotlin.math.ceil

/** Loads the same XML resources used by the module's launcher icon. */
internal object ModuleIcon {
    fun flutterAsset(context: Context, moduleInfo: ApplicationInfo): ByteArray {
        // Resolve R.mipmap against the module APK, not the host resource table.
        // Like Steam-Nova, render the real Android Drawable for the host renderer.
        val info = ApplicationInfo(moduleInfo).apply {
            publicSourceDir = sourceDir
            splitPublicSourceDirs = splitSourceDirs
        }
        val resources = context.packageManager.getResourcesForApplication(info)
        val drawable = checkNotNull(resources.getDrawable(R.mipmap.ic_launcher, null)) {
            "Module launcher icon is unavailable"
        }.mutate()
        // Oversample the existing 24 logical-pixel Flutter icon for clean edges.
        val size = ceil(48 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
        val bitmap = createBitmap(size, size)
        try {
            drawable.setBounds(0, 0, size, size)
            drawable.draw(Canvas(bitmap))
            val png = ByteArrayOutputStream().use { output ->
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                    "Module icon rendering failed"
                }
                Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP)
            }
            // Quark's existing SvgPicture loader needs an SVG container. Generate
            // it at runtime around the rendered PNG; no SVG asset is packaged.
            return """
                <svg xmlns="http://www.w3.org/2000/svg"
                    xmlns:xlink="http://www.w3.org/1999/xlink"
                    width="24" height="24" viewBox="0 0 24 24">
                    <image width="24" height="24" xlink:href="data:image/png;base64,$png"/>
                </svg>
            """.trimIndent().toByteArray(Charsets.UTF_8)
        } finally {
            bitmap.recycle()
        }
    }
}
