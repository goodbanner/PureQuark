package com.purequark.app.ui.extension

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.view.MotionEvent
import android.widget.ScrollView
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

/** Content scrolls normally. Its position indicator is painted and has no input target. */
@android.annotation.SuppressLint("ViewConstructor")
internal class ExtensionMenuScrollView(context: Context) : ScrollView(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val indicatorWidth = Theme.dp(context, 3)
    private val inset = Theme.dp(context, 4)
    private var indicatorGesture = false
    init {
        isFillViewport = false
        isVerticalScrollBarEnabled = false
        isHorizontalScrollBarEnabled = false
        overScrollMode = OVER_SCROLL_NEVER
        setWillNotDraw(false)
    }
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if(event.actionMasked==MotionEvent.ACTION_DOWN) {
            indicatorGesture = getChildAt(0)?.height?.let { it>height } == true &&
                event.x >= width-indicatorWidth-inset*2
        }
        if(indicatorGesture) {
            if(event.actionMasked==MotionEvent.ACTION_UP || event.actionMasked==MotionEvent.ACTION_CANCEL)indicatorGesture=false
            return true
        }
        return super.dispatchTouchEvent(event)
    }
    override fun onScrollChanged(left: Int, top: Int, oldLeft: Int, oldTop: Int) {
        super.onScrollChanged(left, top, oldLeft, oldTop)
        invalidate()
    }
    override fun dispatchDraw(canvas: Canvas) {
        super.dispatchDraw(canvas)
        val viewport = height - paddingTop - paddingBottom
        val range = getChildAt(0)?.height ?: viewport
        val thumb = ExtensionPopupGeometry.thumb(viewport, range, scrollY, height - inset * 2, Theme.dp(context, 24))
            ?: return
        paint.color = Theme.muted(context); paint.alpha = 150
        val left = width - inset - indicatorWidth.toFloat()
        val top = scrollY + inset + thumb.top
        canvas.drawRoundRect(left, top, left + indicatorWidth, top + thumb.height,
            indicatorWidth / 2f, indicatorWidth / 2f, paint)
    }
}
