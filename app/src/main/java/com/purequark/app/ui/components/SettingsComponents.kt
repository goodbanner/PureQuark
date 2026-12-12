package com.purequark.app.ui.components

import android.animation.ValueAnimator
import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.animation.DecelerateInterpolator
import android.widget.ImageButton
import android.widget.ArrayAdapter
import android.widget.CheckedTextView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import androidx.core.graphics.withSave
import kotlin.math.roundToInt

/** Small native UI primitives following PureDuPan's settings row/dialog conventions. */
internal object SettingsComponents {
    data class Colors(val primary: Int, val secondary: Int, val accent: Int, val surface: Int)

    private fun isNight(context: Context): Boolean =
        context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK ==
                Configuration.UI_MODE_NIGHT_YES

    internal fun colors(context: Context): Colors = if (isNight(context)) {
        Colors(0xFFECEDF0.toInt(), 0xB8ECEDF0.toInt(), 0xFF7FB0FF.toInt(), 0xFF17181B.toInt())
    } else {
        Colors(0xFF14171C.toInt(), 0xB3161A22.toInt(), 0xFF4C87F7.toInt(), 0xFFF5F6F8.toInt())
    }

    fun text(context: Context, value: String, size: Float, color: Int): TextView =
        TextView(context).apply {
            text = value
            textSize = size
            setTextColor(color)
            setLineSpacing(dp(context, 2).toFloat(), 1f)
        }

    fun body(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(context, 20), dp(context, 10), dp(context, 20), dp(context, 10))
    }

    fun section(context: Context, value: String, colors: Colors): TextView =
        text(context, value, 12.5f, colors.accent).apply {
            includeFontPadding = false
            letterSpacing = 0.04f
            setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            setPadding(0, dp(context, 14), 0, dp(context, 7))
        }

    fun note(context: Context, value: String, colors: Colors): TextView =
        text(context, value, 12f, colors.secondary).apply {
            setPadding(0, dp(context, 12), 0, dp(context, 4))
        }

    fun switchRow(
        context: Context,
        colors: Colors,
        title: String,
        description: String,
        checked: Boolean,
        editable: Boolean,
        onSave: (Boolean) -> Boolean,
        onAction: (() -> Unit)? = null,
    ): View = switchControl(
        context, colors, title, description, checked, editable, onSave, onAction,
    ).view

    class SwitchControl(val view: View, private val update: (Boolean) -> Unit) {
        /** Synchronize saved state without firing another persistence callback. */
        fun setChecked(value: Boolean) = update(value)
    }

    @Suppress("DEPRECATION")
    fun switchControl(
        context: Context,
        colors: Colors,
        title: String,
        description: String,
        checked: Boolean,
        editable: Boolean,
        onSave: (Boolean) -> Boolean,
        onAction: (() -> Unit)? = null,
    ): SwitchControl {
        val row = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(context, 10), 0, dp(context, 10))
        }
        val labels = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, dp(context, 8), 0)
            addView(text(context, title, 14.5f, colors.primary).apply {
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            })
            addView(text(context, description, 11.5f, colors.secondary).apply {
                setPadding(0, dp(context, 3), 0, 0)
            })
        }
        row.addView(labels, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        if (onAction != null) {
            row.addView(ImageButton(context).apply {
                contentDescription = "打开${title}设置"
                setImageDrawable(SettingsCog(colors.accent))
                setPadding(dp(context, 12), dp(context, 12), dp(context, 12), dp(context, 12))
                val value = TypedValue()
                if (context.theme.resolveAttribute(
                        android.R.attr.selectableItemBackgroundBorderless, value, true,
                    ) && value.resourceId != 0
                ) setBackgroundResource(value.resourceId)
                setOnClickListener { onAction() }
            }, LinearLayout.LayoutParams(dp(context, 48), dp(context, 48)))
        }
        val toggle = Switch(context).apply {
            isChecked = checked
            isEnabled = editable
            contentDescription = title
            showText = false
            minWidth = dp(context, 48)
            minHeight = dp(context, 48)
            thumbTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf(colors.accent, colors.secondary),
            )
            trackTintList = ColorStateList(
                arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                intArrayOf((colors.accent and 0x00FFFFFF) or 0x55000000, 0x33888888),
            )
        }
        var accepted = checked
        var syncing = false
        toggle.setOnCheckedChangeListener { _, value ->
            if (!syncing) {
                val saved = try {
                    editable && onSave(value)
                } catch (_: RuntimeException) {
                    false
                }
                if (saved) {
                    accepted = value
                } else {
                    syncing = true
                    toggle.isChecked = accepted
                    syncing = false
                    Toast.makeText(context, "保存失败，请重新尝试", Toast.LENGTH_SHORT).show()
                }
            }
        }
        if (editable) labels.setOnClickListener { toggle.toggle() }
        row.addView(toggle)
        return SwitchControl(row) { value ->
            syncing = true
            try {
                accepted = value
                toggle.isChecked = value
            } finally {
                syncing = false
            }
        }
    }

    fun show(
        activity: Activity,
        title: String,
        subtitle: String,
        onDismiss: (AlertDialog) -> Unit,
        onDone: (() -> Unit)? = null,
        content: (Context, Colors) -> View,
    ): AlertDialog {
        check(!activity.isFinishing && !activity.isDestroyed) { "Activity is no longer available" }
        val theme = if (isNight(activity)) android.R.style.Theme_DeviceDefault_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val builder = AlertDialog.Builder(activity, theme)
        val context = builder.context
        val colors = colors(context)
        val heading = body(context).apply {
            setPadding(dp(context, 20), dp(context, 20), dp(context, 20), dp(context, 8))
            addView(text(context, title, 22f, colors.primary).apply {
                setTypeface(Typeface.DEFAULT, Typeface.BOLD)
            })
            addView(text(context, subtitle, 11.5f, colors.secondary).apply {
                setPadding(0, dp(context, 4), 0, 0)
            })
        }
        val scroll = ScrollView(context).apply { addView(content(context, colors)) }
        val dialog = builder.setCustomTitle(heading).setView(scroll)
            .setPositiveButton(if (onDone == null) "完成" else "保存并重启") { target, _ ->
                target.dismiss()
                onDone?.invoke()
            }.create()
        return showDialog(activity, dialog, colors, onDismiss)
    }

    /** PureDuPan's default-startup-tab interaction: a single-choice list and Done. */
    fun showSingleChoice(
        activity: Activity,
        title: String,
        choices: List<String>,
        selected: Int,
        editable: Boolean,
        onSave: (Int) -> Boolean,
        onDismiss: (AlertDialog) -> Unit,
    ): AlertDialog {
        require(selected in choices.indices)
        val theme = if (isNight(activity)) android.R.style.Theme_DeviceDefault_Dialog_Alert
        else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val builder = AlertDialog.Builder(activity, theme)
        val context = builder.context
        val colors = colors(context)
        val adapter = object : ArrayAdapter<String>(
            context, android.R.layout.simple_list_item_single_choice, choices,
        ) {
            override fun areAllItemsEnabled(): Boolean = editable
            override fun isEnabled(position: Int): Boolean = editable

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View =
                (super.getView(position, convertView, parent) as CheckedTextView).apply {
                    setTextColor(colors.primary)
                    checkMarkTintList = ColorStateList(
                        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
                        intArrayOf(colors.accent, colors.secondary),
                    )
                    isEnabled = editable
                }
        }
        var accepted = selected
        val dialog = builder.setTitle(title)
            .setSingleChoiceItems(adapter, selected) { target, which ->
                if (which != accepted) {
                    val saved = try {
                        editable && onSave(which)
                    } catch (_: RuntimeException) {
                        false
                    }
                    if (saved) accepted = which else {
                        (target as AlertDialog).listView.setItemChecked(accepted, true)
                        Toast.makeText(context, "保存失败，请重新尝试", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setPositiveButton("完成", null)
            .create()
        return showDialog(activity, dialog, colors, onDismiss)
    }

    @android.annotation.SuppressLint("DiscouragedApi") // AlertDialog's title panel has no public R id.
    internal fun showDialog(
        activity: Activity,
        dialog: AlertDialog,
        colors: Colors,
        onDismiss: (AlertDialog) -> Unit,
        animate: Boolean = true,
    ): AlertDialog {
        check(!activity.isFinishing && !activity.isDestroyed) { "Activity is no longer available" }
        val context = dialog.context
        dialog.setOwnerActivity(activity)
        dialog.setCanceledOnTouchOutside(true)
        val ownerActivity = activity
        val lifecycle = object : Application.ActivityLifecycleCallbacks {
            override fun onActivityDestroyed(activity: Activity) {
                if (activity === ownerActivity) dialog.dismiss()
            }
            override fun onActivityStopped(activity: Activity) {
                // Recents/Home stops an Activity without destroying its window owner.
                if (activity === ownerActivity && activity.isFinishing) dialog.dismiss()
            }
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityStarted(activity: Activity) = Unit
            override fun onActivityResumed(activity: Activity) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
        }
        activity.application.registerActivityLifecycleCallbacks(lifecycle)
        dialog.setOnDismissListener {
            dialog.window?.decorView?.animate()?.cancel()
            activity.application.unregisterActivityLifecycleCallbacks(lifecycle)
            onDismiss(dialog)
        }
        try {
            dialog.show()
            val window = checkNotNull(dialog.window)
            val background = GradientDrawable().apply {
                setColor(colors.surface)
                cornerRadius = dp(context, 22).toFloat()
            }
            window.setBackgroundDrawable(InsetDrawable(background, dp(context, 14)))
            window.setGravity(Gravity.CENTER)
            val available = activity.window.decorView.width.takeIf { it > 0 }
                ?: context.resources.displayMetrics.widthPixels
            window.setLayout(
                minOf(dp(context, 560), maxOf(1, available - dp(context, 24))),
                ViewGroup.LayoutParams.WRAP_CONTENT,
            )
            for (id in listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL)) {
                dialog.getButton(id)?.apply {
                    setTextColor(colors.accent)
                    minHeight = dp(context, 48)
                    minimumHeight = dp(context, 48)
                    setPadding(paddingLeft, 0, paddingRight, 0)
                }
            }
            val titleId = context.resources.getIdentifier("alertTitle", "id", "android")
            window.findViewById<TextView>(titleId)?.textSize = 20f
            if (animate && ValueAnimator.areAnimatorsEnabled()) {
                val decor = window.decorView
                decor.alpha = 0f
                decor.translationY = dp(context, 10).toFloat()
                decor.animate().alpha(1f).translationY(0f).setDuration(220L)
                    .setInterpolator(DecelerateInterpolator(1.2f)).start()
            }
            return dialog
        } catch (error: RuntimeException) {
            activity.application.unregisterActivityLifecycleCallbacks(lifecycle)
            dialog.dismiss()
            throw error
        }
    }

    /** Dim only the parent card; keep the host's existing dim layer unchanged. */
    class ParentShade(private val root: View) : AutoCloseable,
        View.OnLayoutChangeListener, View.OnAttachStateChangeListener {
        private val shade = InsetDrawable(GradientDrawable().apply {
            setColor(0xFF000000.toInt())
            cornerRadius = dp(root.context, 22).toFloat()
        }, dp(root.context, 14)).apply { alpha = 0 }
        private var animator: ValueAnimator? = null

        init {
            shade.setBounds(0, 0, root.width, root.height)
            root.overlay.add(shade)
            root.addOnLayoutChangeListener(this)
            root.addOnAttachStateChangeListener(this)
            if (ValueAnimator.areAnimatorsEnabled()) {
                animator = ValueAnimator.ofInt(0, 64).apply {
                    duration = 220L
                    addUpdateListener { shade.alpha = it.animatedValue as Int }
                    start()
                }
            } else shade.alpha = 64
        }

        override fun close() {
            animator?.removeAllUpdateListeners()
            animator?.cancel()
            animator = null
            root.overlay.remove(shade)
            root.removeOnLayoutChangeListener(this)
            root.removeOnAttachStateChangeListener(this)
        }

        override fun onViewDetachedFromWindow(view: View) = close()
        override fun onViewAttachedToWindow(view: View) = Unit
        override fun onLayoutChange(
            view: View, left: Int, top: Int, right: Int, bottom: Int,
            oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int,
        ) {
            shade.setBounds(0, 0, root.width, root.height)
        }
    }

    /** PureDuPan's settings cog geometry, drawn directly; no resource import needed. */
    private class SettingsCog(color: Int) : Drawable() {
        private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 1.7f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path().apply {
            moveTo(9.408f, 4.96f)
            lineTo(10f, 2f)
            lineTo(14f, 2f)
            lineTo(14.592f, 4.96f)
            cubicTo(15.402f, 5.259f, 16.148f, 5.693f, 16.799f, 6.236f)
            lineTo(19.66f, 5.268f)
            lineTo(21.66f, 8.732f)
            lineTo(19.392f, 10.725f)
            cubicTo(19.536f, 11.568f, 19.536f, 12.432f, 19.392f, 13.275f)
            lineTo(21.66f, 15.268f)
            lineTo(19.66f, 18.732f)
            lineTo(16.799f, 17.764f)
            cubicTo(16.148f, 18.307f, 15.402f, 18.741f, 14.592f, 19.04f)
            lineTo(14f, 22f)
            lineTo(10f, 22f)
            lineTo(9.408f, 19.04f)
            cubicTo(8.598f, 18.741f, 7.852f, 18.307f, 7.201f, 17.764f)
            lineTo(4.34f, 18.732f)
            lineTo(2.34f, 15.268f)
            lineTo(4.608f, 13.275f)
            cubicTo(4.464f, 12.432f, 4.464f, 11.568f, 4.608f, 10.725f)
            lineTo(2.34f, 8.732f)
            lineTo(4.34f, 5.268f)
            lineTo(7.201f, 6.236f)
            cubicTo(7.852f, 5.693f, 8.598f, 5.259f, 9.408f, 4.96f)
            close()
        }

        override fun draw(canvas: Canvas) {
            canvas.withSave {
                val size = minOf(bounds.width(), bounds.height()).toFloat()
                translate(bounds.exactCenterX() - size / 2f, bounds.exactCenterY() - size / 2f)
                scale(size / 24f, size / 24f)
                drawPath(path, paint)
                drawCircle(12f, 12f, 3f, paint)
            }
        }

        override fun setAlpha(alpha: Int) {
            paint.alpha = alpha
            invalidateSelf()
        }

        override fun setColorFilter(colorFilter: ColorFilter?) {
            paint.colorFilter = colorFilter
            invalidateSelf()
        }

        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()
}
