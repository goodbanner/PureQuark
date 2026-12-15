package com.purequark.app.ui.extension

import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

internal object ExtensionUiTheme {
    fun dp(c: Context, value: Int): Int = (value * c.resources.displayMetrics.density).roundToInt()
    fun night(c: Context): Boolean = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    fun foreground(c: Context): Int = if (night(c)) 0xffe3e3e3.toInt() else 0xff202124.toInt()
    fun muted(c: Context): Int = if (night(c)) 0xffb7b7b7.toInt() else 0xff5f6368.toInt()
    fun surface(c: Context): Int = if (night(c)) 0xff292a2d.toInt() else Color.WHITE
    fun accent(c: Context): Int = if (night(c)) 0xffa8c7fa.toInt() else 0xff0b57d0.toInt()
    fun shape(c: Context, radius: Int = 0): GradientDrawable = GradientDrawable().apply {
        setColor(surface(c)); cornerRadius = dp(c, radius).toFloat()
    }
    fun text(c: Context, value: String, size: Float = 16f, bold: Boolean = false): TextView = TextView(c).apply {
        text = value; textSize = size; includeFontPadding = false; setTextColor(foreground(c))
        if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
    }
    fun column(c: Context): LinearLayout = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
    fun row(c: Context): LinearLayout = LinearLayout(c).apply {
        orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        minimumHeight = dp(c, 48)
        setPadding(dp(c, 24), dp(c, 4), dp(c, 24), dp(c, 4))
    }
    fun line(c: Context): View = View(c).apply {
        setBackgroundColor(if (night(c)) 0xff454746.toInt() else 0x10000000)
        layoutParams = LinearLayout.LayoutParams(-1, dp(c, 1).coerceAtLeast(1))
    }
    fun clickable(view: View, action: () -> Unit) {
        view.background = RippleDrawable(ColorStateList.valueOf(0x18000000), null, shape(view.context))
        view.isFocusable = true
        view.setOnClickListener { action() }
    }
}



