package com.purequark.app.ui.extension

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.Drawable
import org.json.JSONArray
import org.json.JSONObject
import androidx.core.graphics.toColorInt

/** Badge rendering belongs to the browser action, independent of the extension package. */
internal class ExtensionActionIcon(private val icon:Drawable,private val state:JSONObject):Drawable() {
    private val paint=Paint(Paint.ANTI_ALIAS_FLAG)
    override fun draw(canvas:Canvas) {
        icon.bounds=bounds;icon.draw(canvas)
        val text=state.optString("badgeText").take(4);if(text.isEmpty())return
        val height=bounds.height()*.48f;val right=bounds.right.toFloat();val top=bounds.top.toFloat()
        paint.textSize=height*.74f;paint.typeface=android.graphics.Typeface.DEFAULT_BOLD
        val width=maxOf(height,paint.measureText(text)+height*.3f)
        paint.color=color(state.opt("badgeBackgroundColor"),Color.DKGRAY)
        canvas.drawRoundRect(right-width,top,right,top+height,height*.15f,height*.15f,paint)
        paint.color=color(state.opt("badgeTextColor"),Color.WHITE)
        canvas.drawText(text,right-width/2-paint.measureText(text)/2,top+height/2-(paint.ascent()+paint.descent())/2,paint)
    }
    private fun color(value:Any?,fallback:Int):Int=runCatching {
        if(value is JSONArray)Color.argb(value.getInt(3),value.getInt(0),value.getInt(1),value.getInt(2))
        else (value as String).toColorInt()
    }.getOrDefault(fallback)
    override fun setAlpha(alpha:Int){icon.alpha=alpha}
    override fun setColorFilter(colorFilter:ColorFilter?){icon.colorFilter=colorFilter}
    @Deprecated("Drawable compatibility") override fun getOpacity():Int=PixelFormat.TRANSLUCENT
}
