package com.purequark.app.ui.extension

import kotlin.math.roundToInt

/** Pure pixel geometry, independent of the anchor's local coordinate system. */
internal object ExtensionPopupGeometry {
    data class Placement(val left: Int, val width: Int)

    /** Preserve the existing physical left gap, then mirror it on the right. */
    fun centeredPanel(left: Int, right: Int, anchorRight: Int, previousWidth: Int): Placement {
        val span = (right - left).coerceAtLeast(1)
        val oldLeft = (anchorRight - previousWidth).coerceIn(left, right - 1)
        val inset = (oldLeft - left).coerceIn(0, (span - 1) / 2)
        return Placement(left + inset, (span - inset * 2).coerceAtLeast(1))
    }

    fun contextMenuWidth(available: Int, density: Float): Int =
        minOf((176 * density).roundToInt(), (available * .48f).roundToInt()).coerceAtLeast(1)

    data class Thumb(val top: Float, val height: Float)
    fun thumb(viewport: Int, range: Int, offset: Int, track: Int, minimum: Int): Thumb? {
        if (viewport !in 1 until range || track <= 0) return null
        val size = (track.toFloat() * viewport / range).coerceIn(minOf(minimum, track).toFloat(), track.toFloat())
        val fraction = offset.coerceIn(0, range - viewport).toFloat() / (range - viewport)
        return Thumb((track - size) * fraction, size)
    }
}
