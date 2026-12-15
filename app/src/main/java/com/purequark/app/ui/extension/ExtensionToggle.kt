package com.purequark.app.ui.extension

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

/** Explicit Material-like geometry avoids inheriting Quark's platform Switch theme. */
@android.annotation.SuppressLint("ViewConstructor") // Programmatic-only control with an explicit state and callback.
internal class ExtensionToggle(context: Context, private var checked: Boolean, enabled: Boolean,
    private val changed: (Boolean) -> Unit) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val track = RectF()
    init {
        isEnabled = enabled; isFocusable = true; isClickable = enabled
        setOnClickListener {
            checked = !checked; invalidate()
            sendAccessibilityEvent(AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED)
            changed(checked)
        }
    }
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        setMeasuredDimension(resolveSize(Theme.dp(context,52),widthMeasureSpec),
            resolveSize(Theme.dp(context,48),heightMeasureSpec))
    }
    override fun onDraw(canvas: Canvas) {
        val density = resources.displayMetrics.density
        track.set(width / 2f - 21*density,height/2f-13*density,width/2f+21*density,height/2f+13*density)
        paint.color = if (checked) Theme.accent(context) else if (Theme.night(context)) 0xff444746.toInt() else 0xffe1e3e1.toInt()
        paint.alpha = if (isEnabled) 255 else 110
        paint.style = Paint.Style.FILL
        canvas.drawRoundRect(track,13*density,13*density,paint)
        if (!checked) {
            paint.style = Paint.Style.STROKE; paint.strokeWidth=1.5f*density
            paint.color=Theme.muted(context); canvas.drawRoundRect(track,13*density,13*density,paint)
        }
        paint.style=Paint.Style.FILL
        paint.color=if(checked) 0xffffffff.toInt() else Theme.muted(context)
        paint.alpha=if(isEnabled)255 else 110
        canvas.drawCircle(if(checked)track.right-13*density else track.left+13*density,
            track.centerY(),if(checked)10*density else 7*density,paint)
    }
    @Suppress("DEPRECATION")
    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className="android.widget.Switch";info.isCheckable=true;info.isChecked=checked
    }
}

