package com.purequark.app.feature.browser.host

import android.view.View
import android.widget.FrameLayout
import android.widget.LinearLayout

/** Own only the inserted sibling and restore the exact original page layout parameters. */
internal class BrowserViewportBinding private constructor(
    private val parent: LinearLayout,
    private val page: View,
    private val original: LinearLayout.LayoutParams,
    private val toolbar: View,
) : AutoCloseable {
    private var visible = false
    fun show(value: Boolean) {
        if (visible == value) return
        visible = value
        toolbar.visibility = if (value) View.VISIBLE else View.GONE
        page.layoutParams = if (value) LinearLayout.LayoutParams(original).apply { height = 0; weight = 1f }
            else LinearLayout.LayoutParams(original)
    }

    override fun close() {
        show(false)
        if (toolbar.parent === parent) parent.removeView(toolbar)
    }

    companion object {
        fun attach(root: FrameLayout, page: View, toolbar: View): BrowserViewportBinding {
            val parent = page.parent as? LinearLayout ?: error("Web page parent is not LinearLayout")
            check(parent.orientation == LinearLayout.VERTICAL && parent.parent === root) { "Web root structure changed" }
            check(parent.childCount == 2 && parent.getChildAt(1) === page &&
                parent.getChildAt(0) is FrameLayout) { "Web page siblings changed" }
            val params = page.layoutParams as? LinearLayout.LayoutParams ?: error("Web page layout params changed")
            toolbar.visibility = View.GONE
            parent.addView(toolbar, parent.indexOfChild(page), LinearLayout.LayoutParams(-1, -2))
            return BrowserViewportBinding(parent, page, LinearLayout.LayoutParams(params), toolbar)
        }
    }
}

