package com.purequark.app.ui.extension

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import kotlin.math.min
import androidx.core.graphics.withSave

internal class ExtensionIconDrawable(private val kind: Kind, color: Int) : Drawable() {
    enum class Kind { EXTENSION, MENU, CLOSE, BACK, MORE, PIN, STORE, SETTINGS, CHEVRON }
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = color; style = Paint.Style.STROKE; strokeWidth = 1.8f
        strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
    }
    private val path = Path().apply {
        if (kind == Kind.PIN) {
            moveTo(9f,3f);lineTo(18f,6f);lineTo(15f,10f);lineTo(15f,15f)
            lineTo(10f,13f);lineTo(5f,20f);lineTo(7f,12f);lineTo(5f,9f);close()
        } else if (kind == Kind.EXTENSION) {
            moveTo(4f,5f);lineTo(9f,5f);cubicTo(7f,0f,15f,0f,13f,5f);lineTo(19f,5f)
            lineTo(19f,10f);cubicTo(24f,8f,24f,16f,19f,14f);lineTo(19f,20f)
            lineTo(13f,20f);cubicTo(15f,15f,7f,15f,9f,20f);lineTo(4f,20f);close()
        }
    }
    override fun draw(canvas: Canvas) {
        canvas.withSave {
        val scale = min(bounds.width(), bounds.height()) / 24f
        canvas.translate(bounds.exactCenterX() - scale * 12, bounds.exactCenterY() - scale * 12)
        canvas.scale(scale, scale)
        when (kind) {
            Kind.MENU, Kind.MORE -> repeat(3) { index ->
                paint.style = Paint.Style.FILL; canvas.drawCircle(12f, 5f+7f*index, 1.5f, paint)
            }
            Kind.CLOSE -> { canvas.drawLine(5f,5f,19f,19f,paint); canvas.drawLine(19f,5f,5f,19f,paint) }
            Kind.BACK -> { canvas.drawLine(19f,12f,5f,12f,paint); canvas.drawLine(5f,12f,12f,5f,paint); canvas.drawLine(5f,12f,12f,19f,paint) }
            Kind.CHEVRON -> { canvas.drawLine(9f,6f,15f,12f,paint); canvas.drawLine(15f,12f,9f,18f,paint) }
            Kind.PIN -> canvas.drawPath(path,paint)
            Kind.STORE -> {
                canvas.drawRoundRect(3f,5f,18f,21f,2f,2f,paint)
                canvas.drawLine(3f,9f,18f,9f,paint);canvas.drawLine(7f,5f,8f,1f,paint)
                canvas.drawLine(8f,1f,14f,1f,paint);canvas.drawLine(14f,1f,17f,5f,paint)
                canvas.drawCircle(17f,17f,3.5f,paint);canvas.drawLine(19.5f,19.5f,23f,23f,paint)
            }
            Kind.SETTINGS -> {
                val gear=Path()
                repeat(32) { index->
                    val angle=Math.PI*2*index/32-Math.PI/2
                    val radius=if(index%4 in 1..2)10f else 8f
                    val x=12f+kotlin.math.cos(angle).toFloat()*radius
                    val y=12f+kotlin.math.sin(angle).toFloat()*radius
                    if(index==0)gear.moveTo(x,y)else gear.lineTo(x,y)
                }
                gear.close();canvas.drawPath(gear,paint);canvas.drawCircle(12f,12f,3f,paint)
            }
            Kind.EXTENSION -> {
                canvas.drawPath(path,paint)
            }
        }
        paint.style = Paint.Style.STROKE
        }
    }
    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter = colorFilter }
    @Suppress("OVERRIDE_DEPRECATION")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}



