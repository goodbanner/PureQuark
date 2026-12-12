package com.purequark.app.ui.components

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.ApplicationInfo
import androidx.annotation.StringRes
import android.content.res.Configuration
import android.graphics.*
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.view.*
import android.view.animation.OvershootInterpolator
import android.widget.*
import androidx.core.graphics.withSave
import java.util.WeakHashMap

/** PureDuPan debug-row metrics, actions and native dialog presentation. */
internal object DebugUi {
    enum class Icon { SCAN, EXPORT, IMPORT, DELETE, RESET }
    private val opened = WeakHashMap<AlertDialog, Boolean>()
    @Volatile private var moduleInfo: ApplicationInfo? = null
    fun bindModule(info: ApplicationInfo) {
        moduleInfo = ApplicationInfo(info).apply {
            publicSourceDir = sourceDir
            splitPublicSourceDirs = splitSourceDirs
        }
    }
    fun string(context: Context, @StringRes id: Int, vararg args: Any): String {
        val resources = context.packageManager.getResourcesForApplication(checkNotNull(moduleInfo))
        return resources.getString(id, *args)
    }
    fun dp(c: Context, n: Float): Int = (n * c.resources.displayMetrics.density).toInt()
    fun night(c: Context): Boolean = c.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK == Configuration.UI_MODE_NIGHT_YES
    fun divider(c: Context): Int = if (night(c)) 0x1fffffff else 0x14000000
    fun muted(c: Context): Int = if (night(c)) 0x80ecedf0.toInt() else 0x73161a22
    fun text(c: Context, value: String, size: Float, bold: Boolean = false): TextView = TextView(c).apply {
        text = value; textSize = size; includeFontPadding = false
        if (bold) typeface = Typeface.DEFAULT_BOLD
        setTextColor(SettingsComponents.colors(c).primary)
    }
    fun press(v: View) {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        v.animate().cancel(); v.scaleX = 0.82f; v.scaleY = 0.82f
        v.animate().scaleX(1f).scaleY(1f).setDuration(180).setInterpolator(OvershootInterpolator(3f)).start()
    }
    fun badge(c: Context, value: String, onClick: () -> Unit): TextView = text(c,value,12.5f,true).apply {
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        minHeight = dp(c,30f); gravity = Gravity.CENTER
        setPadding(dp(c,12f),dp(c,6f),dp(c,12f),dp(c,6f))
        background = GradientDrawable().apply {
            cornerRadius = dp(c,16f).toFloat()
            setColor(if (night(c)) 0xff1d1f23.toInt() else 0xfff4f6fa.toInt())
            setStroke(dp(c,1f).coerceAtLeast(1),divider(c))
        }
        setOnClickListener { press(this); onClick() }
        setBadgeValue(this,value)
    }
    fun setBadgeValue(view: TextView, value: String) {
        val text = android.text.SpannableString(value)
        val slash = value.indexOf('/')
        if (slash > 0) {
            var end = slash
            while (end > 0 && value[end-1].isWhitespace()) end--
            var start = end
            while (start > 0 && value[start-1].isDigit()) start--
            if (start < end) text.setSpan(android.text.style.ForegroundColorSpan(SettingsComponents.colors(view.context).accent),
                start,end,android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        view.text = text
    }
    fun row(c: Context, title: String, description: String, badge: View? = null): LinearLayout {
        val row = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            setPadding(0,dp(c,11f),0,dp(c,11f))
        }
        val labels = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        labels.addView(LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            addView(text(c,title,14.5f,true).apply { setLineSpacing(1.5f*c.resources.displayMetrics.density,1f) })
            if (badge != null) addView(badge,LinearLayout.LayoutParams(-2,-2).apply { leftMargin = dp(c,8f) })
        })
        labels.addView(text(c,description,11.5f).apply {
            setTextColor(SettingsComponents.colors(c).secondary)
            setPadding(0,dp(c,3f),dp(c,14f),0)
            setLineSpacing(c.resources.displayMetrics.density,1f)
        })
        row.addView(labels,LinearLayout.LayoutParams(0,-2,1f))
        return row
    }
    fun action(row: LinearLayout, icon: Icon, label: String, enabled: Boolean = true, onClick: () -> Unit) {
        val c = row.context
        row.addView(ImageButton(c).apply {
            contentDescription = label; tooltipText = label; isEnabled = enabled
            alpha = if (enabled) 1f else 0.42f
            setImageDrawable(ActionDrawable(icon,SettingsComponents.colors(c).accent,c.resources.displayMetrics.density))
            setBackgroundColor(Color.TRANSPARENT); scaleType = ImageView.ScaleType.CENTER
            setPadding(dp(c,6f),dp(c,6f),dp(c,6f),dp(c,6f))
            setOnClickListener { press(this); onClick() }
        },LinearLayout.LayoutParams(dp(c,48f),dp(c,48f)))
    }
    @Suppress("DEPRECATION")
    fun toggle(row: LinearLayout, checked: Boolean, editable: Boolean, onSave: (Boolean) -> Boolean) {
        val c = row.context
        val accent = SettingsComponents.colors(c).accent
        val control = Switch(c).apply {
            isChecked = checked; isEnabled = editable
            thumbTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),
                intArrayOf(accent,if (night(c)) 0xffd8dbe1.toInt() else 0xfffafafa.toInt()))
            trackTintList = android.content.res.ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked),intArrayOf()),
                if (night(c)) intArrayOf(0x807fb0ff.toInt(),0x55ffffff) else intArrayOf(0x704c87f7,0x33000000))
        }
        var reverting = false
        control.setOnCheckedChangeListener { _, value ->
            if (!reverting && !onSave(value)) {
                reverting = true; control.isChecked = !value; reverting = false
                Toast.makeText(c,"保存失败，请重新尝试",Toast.LENGTH_SHORT).show()
            }
        }
        row.addView(control)
    }
    fun builder(activity: Activity): AlertDialog.Builder = AlertDialog.Builder(activity,
        if (night(activity)) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert)
    @android.annotation.SuppressLint("DiscouragedApi") // Native AlertDialog panel ids match the reference presentation.
    fun show(activity: Activity, dialog: AlertDialog, parent: AlertDialog? = null, onDismiss: () -> Unit = {}): AlertDialog {
        var shade: SettingsComponents.ParentShade? = null
        dialog.create()
        dialog.window?.setWindowAnimations(android.R.style.Animation_Dialog)
        val shown = SettingsComponents.showDialog(activity,dialog,SettingsComponents.colors(dialog.context), onDismiss = {
            opened.remove(it); shade?.close(); onDismiss()
        }, animate = false)
        opened[shown] = true
        dialog.window?.let { window ->
            val resources = dialog.context.resources
            window.findViewById<View>(resources.getIdentifier("title_template","id","android"))?.let { title ->
                title.setPadding(title.paddingLeft,dp(dialog.context,20f),title.paddingRight,dp(dialog.context,10f))
            }
            window.decorView.findViewById<View>(android.R.id.custom)?.setPadding(0,0,0,0)
            (dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.parent as? LinearLayout)?.let { buttons ->
                buttons.setPadding(buttons.paddingLeft,dp(dialog.context,2f),buttons.paddingRight,dp(dialog.context,2f))
                buttons.minimumHeight=0
            }
        }
        parent?.window?.decorView?.takeIf { it.isAttachedToWindow }?.let {
            dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            shade = SettingsComponents.ParentShade(it)
        }
        return shown
    }
    fun closeAll() { opened.keys.toList().forEach { it.dismiss() }; opened.clear() }
    fun line(c: Context): View = View(c).apply {
        setBackgroundColor(divider(c))
        layoutParams = LinearLayout.LayoutParams(-1,dp(c,0.8f).coerceAtLeast(1)).apply {
            topMargin = dp(c,9.6f); bottomMargin = dp(c,9.6f)
        }
    }
    private class ActionDrawable(val icon: Icon, val color: Int, val density: Float): Drawable() {
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color=this@ActionDrawable.color; strokeCap=Paint.Cap.ROUND; strokeJoin=Paint.Join.ROUND }
        override fun getIntrinsicWidth() = (24*density).toInt()
        override fun getIntrinsicHeight() = (24*density).toInt()
        override fun draw(canvas: Canvas) = canvas.withSave {
            val scale = minOf(bounds.width(),bounds.height())/24f
            translate(bounds.left+(bounds.width()-24*scale)/2,bounds.top+(bounds.height()-24*scale)/2)
            scale(scale,scale); paint.color=color; paint.style=Paint.Style.STROKE; paint.strokeWidth=1.9f
            when(icon) {
                Icon.DELETE -> {
                    drawLine(4.8f,6f,19.2f,6f,paint);drawLine(9f,3.9f,15f,3.9f,paint)
                    drawLine(7f,8f,7f,19f,paint);drawLine(17f,8f,17f,19f,paint);drawLine(7f,19f,17f,19f,paint)
                    drawLine(10f,9.6f,10f,17f,paint);drawLine(14f,9.6f,14f,17f,paint)
                }
                Icon.IMPORT,Icon.EXPORT -> {
                    drawLine(12f,3.9f,12f,14.5f,paint)
                    val end=if(icon==Icon.IMPORT) 3.9f else 14.5f
                    val start=if(icon==Icon.IMPORT) 8.4f else 10f
                    drawLine(7.5f,start,12f,end,paint);drawLine(16.5f,start,12f,end,paint)
                    drawLine(4.8f,15f,4.8f,19f,paint);drawLine(4.8f,19f,19.2f,19f,paint);drawLine(19.2f,19f,19.2f,15f,paint)
                }
                Icon.RESET -> {
                    scale(-1f,1f,12f,12f);drawArc(RectF(4.7f,4.7f,19.3f,19.3f),35f,292f,false,paint)
                    drawPath(Path().apply { moveTo(18.2f,4.2f);lineTo(19.7f,8.6f);lineTo(15.1f,8.2f) },paint)
                }
                Icon.SCAN -> {
                    paint.style=Paint.Style.FILL
                    drawPath(Path().apply { moveTo(5.8f,5.2f);lineTo(14.6f,12f);lineTo(5.8f,18.8f);close() },paint)
                    drawRoundRect(RectF(16.1f,5.3f,18.2f,18.7f),0.55f,0.55f,paint)
                    drawRoundRect(RectF(20f,5.3f,22.1f,18.7f),0.55f,0.55f,paint)
                }
            }
        }
        override fun setAlpha(alpha: Int) { paint.alpha=alpha;invalidateSelf() }
        override fun setColorFilter(colorFilter: ColorFilter?) { paint.colorFilter=colorFilter;invalidateSelf() }
        @Suppress("DEPRECATION","OVERRIDE_DEPRECATION") override fun getOpacity() = PixelFormat.TRANSLUCENT
    }
}
