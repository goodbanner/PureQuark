package com.purequark.app.ui.extension

import android.app.Activity
import android.app.Dialog
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.view.Gravity
import android.view.View
import android.view.Window
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.core.graphics.drawable.toDrawable
import com.purequark.app.feature.extension.model.ExtensionRecord

/** Host-independent rendering of Chromium's icon/title, scroll body and dual controls. */
internal object ExtensionConfirmationDialog {
    fun show(activity: Activity, record: ExtensionRecord, title: String, positive: String,
             messages: List<String> = emptyList(), checkbox: String? = null,
             icon: ((ImageView) -> Unit)? = null, complete: (approved: Boolean, checked: Boolean) -> Unit): Dialog {
        val dialog = Dialog(activity)
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        val dp: (Int) -> Int = { ExtensionUiTheme.dp(activity, it) }
        val root = ExtensionUiTheme.column(activity).apply {
            background = ExtensionUiTheme.shape(activity, 24)
            clipToOutline = true
        }
        val header = LinearLayout(activity).apply {
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(24), dp(24), dp(24))
        }
        val image = ImageView(activity).apply {
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(ExtensionIconDrawable(ExtensionIconDrawable.Kind.EXTENSION, ExtensionUiTheme.foreground(activity)))
        }
        header.addView(image, LinearLayout.LayoutParams(dp(36), dp(36)).apply { marginEnd = dp(8) })
        ExtensionIconLoader.bind(image, record)
        icon?.invoke(image)
        header.addView(ExtensionUiTheme.text(activity, title, 22f), LinearLayout.LayoutParams(0, -2, 1f))
        root.addView(header)
        val body = ExtensionUiTheme.column(activity).apply { setPadding(dp(24), dp(16), dp(24), dp(16)) }
        messages.forEachIndexed { index, message ->
            body.addView(ExtensionUiTheme.text(activity, message, 14f).apply {
                setTextColor(if (index == 0) ExtensionUiTheme.foreground(activity) else ExtensionUiTheme.muted(activity))
                setLineSpacing(dp(4).toFloat(), 1f)
            }, LinearLayout.LayoutParams(-1, -2).apply { if (index > 0) topMargin = dp(16) })
        }
        val check = checkbox?.let { label -> CheckBox(activity).apply {
            text = label; textSize = 14f; minimumHeight = dp(48)
            setTextColor(ExtensionUiTheme.foreground(activity))
            buttonTintList = ColorStateList.valueOf(ExtensionUiTheme.muted(activity))
            setPadding(0, 0, 0, 0)
        }.also { body.addView(it) } }
        // Preserve buttons on small windows and at large accessibility font sizes.
        val scroll = ScrollView(activity).apply { isFillViewport = false; addView(body) }
        root.addView(scroll, LinearLayout.LayoutParams(-1, 0, 1f))
        val buttons = LinearLayout(activity).apply {
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setPadding(dp(24), dp(16), dp(16), dp(20))
        }
        var answered = false
        fun answer(approved: Boolean) {
            if (answered) return
            answered = true
            try { complete(approved, approved && check?.isChecked == true) } finally { dialog.dismiss() }
        }
        buttons.addView(button(activity, "取消", false) { answer(false) })
        buttons.addView(button(activity, positive, true) { answer(true) }, LinearLayout.LayoutParams(-2, -2).apply { marginStart = dp(16) })
        root.addView(buttons)
        dialog.setContentView(root)
        dialog.setCanceledOnTouchOutside(true)
        dialog.setOnCancelListener { answer(false) }
        dialog.setOnDismissListener { answer(false) }
        dialog.window?.apply {
            setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
            decorView.setPadding(0, 0, 0, 0)
            addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            attributes = attributes.apply { dimAmount = 0.6f }
        }
        dialog.show()
        val bounds = activity.window.decorView
        val width = bounds.width.takeIf { it > 0 } ?: activity.resources.displayMetrics.widthPixels
        val height = bounds.height.takeIf { it > 0 } ?: activity.resources.displayMetrics.heightPixels
        val portrait = width <= height
        val available = (width * if (portrait) 0.95f else 0.65f).toInt()
        val dialogWidth = available.coerceAtMost(dp(560))
        val maxHeight = minOf(dp(560), (height * 0.85f).toInt())
        buttons.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        if (buttons.measuredWidth > dialogWidth) {
            buttons.orientation = LinearLayout.VERTICAL
            (buttons.getChildAt(1).layoutParams as LinearLayout.LayoutParams).apply { marginStart = 0; topMargin = dp(8) }
        }
        // Measure at the actual dialog width before limiting only the scroll body.
        root.measure(View.MeasureSpec.makeMeasureSpec(dialogWidth, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val desired = root.measuredHeight.coerceAtMost(maxHeight)
        dialog.window?.setLayout(dialogWidth, desired)
        return dialog
    }

    private fun button(activity: Activity, label: String, filled: Boolean, action: () -> Unit): TextView {
        val dp: (Int) -> Int = { ExtensionUiTheme.dp(activity, it) }
        val accent = ExtensionUiTheme.accent(activity)
        val shape = GradientDrawable().apply { cornerRadius = dp(28).toFloat(); setColor(if (filled) accent else Color.TRANSPARENT) }
        return ExtensionUiTheme.text(activity, label, 14f, bold = true).apply {
            gravity = Gravity.CENTER; minimumHeight = dp(48); minWidth = dp(88)
            setPadding(dp(24), dp(8), dp(24), dp(8))
            setTextColor(if (filled) { if (ExtensionUiTheme.night(activity)) 0xff062e6f.toInt() else Color.WHITE } else accent)
            background = RippleDrawable(ColorStateList.valueOf(0x22000000), shape, null)
            isFocusable = true; setOnClickListener { action() }
        }
    }
}
