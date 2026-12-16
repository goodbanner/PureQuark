package com.purequark.app.ui.extension

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Path
import androidx.core.graphics.drawable.toDrawable
import android.view.Gravity
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.PopupWindow
import com.purequark.app.ui.extension.ExtensionUiTheme as Theme

internal class ExtensionPopupSurface(context: Context, private val content: View, private val anchor: View, maxDp: Int,
                                     kind: Kind) :
    PopupWindow(context) {
    enum class Kind { PANEL, OVERFLOW, CONTEXT, ACTION }
    private val menu = kind in setOf(Kind.OVERFLOW, Kind.CONTEXT)
    private val margin = Theme.dp(context, if(menu) 0 else 6)
    private val menuBackground = if(menu) ExtensionMenuBackground.create(context) else null
    private val shadowInsets = Rect().also { menuBackground?.getPadding(it) }
    private val shell = FrameLayout(context).apply { clipChildren = false; clipToPadding = false
        background = menuBackground
        setPadding(margin+shadowInsets.left, margin+shadowInsets.top,
            margin+shadowInsets.right, margin+shadowInsets.bottom) }
    private val card = FrameLayout(context).apply {
        background = Theme.shape(context, if (kind == Kind.ACTION) 0 else 24); clipToOutline = true
        elevation = Theme.dp(context, if (menu) 0 else 3).toFloat()
        addView(content, FrameLayout.LayoutParams(-1, -2))
    }
    private var closing = false
    private var animation: AnimatorSet? = null
    private val bounds = Rect().also { anchor.getWindowVisibleDisplayFrame(it) }
    private val anchorLocation = IntArray(2).also(anchor::getLocationOnScreen)
    private val availableHeight = maxOf(bounds.bottom-anchorLocation[1]-anchor.height, anchorLocation[1]-bounds.top)
        .minus(Theme.dp(context,12)).coerceAtLeast(1)
    private val maximum = if(kind == Kind.CONTEXT) minOf(availableHeight, Theme.dp(context,360)) else availableHeight
    private var placement: ExtensionPopupGeometry.Placement? = null

    init {
        shell.addView(card, FrameLayout.LayoutParams(-1, -2))
        contentView = shell
        width = minOf(Theme.dp(context, maxDp) + margin * 2 + shadowInsets.left+shadowInsets.right,
            bounds.width() - Theme.dp(context, 4))
        when(kind) {
            Kind.PANEL -> {
                placement = ExtensionPopupGeometry.centeredPanel(bounds.left,bounds.right,
                    anchorLocation[0]+anchor.width,width)
                width = checkNotNull(placement).width
            }
            Kind.CONTEXT -> width = ExtensionPopupGeometry.contextMenuWidth(bounds.width(),context.resources.displayMetrics.density)
            Kind.OVERFLOW -> Unit
            Kind.ACTION -> Unit
        }
        height = -2
        isFocusable = true; isOutsideTouchable = true; isClippingEnabled = true
        setBackgroundDrawable(Color.TRANSPARENT.toDrawable())
        elevation = 0f; animationStyle = 0
        inputMethodMode = INPUT_METHOD_NOT_NEEDED
        shell.setOnClickListener { dismiss() }
        card.isClickable = true
        updateSize()
    }

    fun show() {
        updateSize()
        val defaultLeft = if(anchor.layoutDirection == View.LAYOUT_DIRECTION_RTL) anchorLocation[0]
        else anchorLocation[0]+anchor.width-width
        val targetLeft = placement?.left ?: defaultLeft.coerceIn(bounds.left,(bounds.right-width).coerceAtLeast(bounds.left))
        showAsDropDown(anchor, targetLeft-defaultLeft, -margin, Gravity.END)
        shell.post {
            shell.pivotX = if (shell.layoutDirection == View.LAYOUT_DIRECTION_RTL) shell.width * .05f else shell.width * .95f
            shell.pivotY = if (isAboveAnchor) shell.height.toFloat() else 0f
            animateCard(true)
        }
    }
    fun updateSize() {
        val horizontalPadding = shell.paddingLeft + shell.paddingRight
        val verticalPadding = shell.paddingTop + shell.paddingBottom
        content.forceLayout()
        content.measure(View.MeasureSpec.makeMeasureSpec((width - horizontalPadding).coerceAtLeast(0), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec((maximum - verticalPadding).coerceAtLeast(0), View.MeasureSpec.AT_MOST))
        val desired = (content.measuredHeight + verticalPadding).coerceIn(1, maximum)
        if (height == desired) return
        height = desired
        if (isShowing) update(width, height)
    }
    private fun animateCard(enter: Boolean) {
        animation?.cancel()
        val from = if (enter) 0f else 1f
        val to = if (enter) 1f else .5f
        animation = AnimatorSet().apply {
            playTogether(ObjectAnimator.ofFloat(shell, View.SCALE_X, from, to),
                ObjectAnimator.ofFloat(shell, View.SCALE_Y, from, to),
                ObjectAnimator.ofFloat(shell, View.ALPHA, if (enter) 0f else 1f, if (enter) 1f else 0f))
            duration = if (enter) 250 else 150
            interpolator = PathInterpolator(Path().apply {
                moveTo(0f,0f)
                cubicTo(.05f,0f,.133333f,.06f,.166666f,.4f)
                cubicTo(.208333f,.82f,.25f,1f,1f,1f)
            })
            if (!enter) addListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) { finishDismiss() }
            })
            start()
        }
    }
    override fun dismiss() {
        if (closing || !isShowing) return
        closing = true
        animateCard(false)
    }
    fun dismissImmediately() {
        closing = true
        animation?.removeAllListeners(); animation?.cancel(); animation = null
        finishDismiss()
    }
    private fun finishDismiss() { animation = null; super.dismiss() }
}
