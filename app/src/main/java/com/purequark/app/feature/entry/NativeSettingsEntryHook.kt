package com.purequark.app.feature.entry

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.ApplicationInfo
import android.graphics.drawable.Drawable
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.purequark.app.R
import com.purequark.app.hook.ModuleMain
import com.purequark.app.ui.settings.ModuleSettingsDialog
import io.github.libxposed.api.XposedInterface
import java.lang.ref.WeakReference
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.util.WeakHashMap

internal class NativeSettingsEntryHook(private val module: ModuleMain, private val loader: ClassLoader) {
    private val handler = Handler(Looper.getMainLooper())
    private val handles = mutableListOf<XposedInterface.HookHandle>()
    private val watched = WeakHashMap<ScrollView, Boolean>()
    private var activity = WeakReference<Activity>(null)
    private var addedReported = false
    private var failedReported = false

    fun install() {
        try {
            val main = Class.forName(MAIN_VIEW, false, loader)
            check(ScrollView::class.java.isAssignableFrom(main)) { "Main settings is not a ScrollView" }
            for (constructor in main.declaredConstructors) {
                hook(constructor) { chain ->
                    val result = chain.proceed()
                    observe(chain.thisObject as ScrollView)
                    result
                }
            }
            val resume = Instrumentation::class.java.getDeclaredMethod("callActivityOnResume", Activity::class.java)
            hook(resume) { chain ->
                val result = chain.proceed()
                val current = chain.getArg(0) as Activity
                if (current.packageName == ModuleMain.HOST) activity = WeakReference(current)
                result
            }
            val base = checkNotNull(main.superclass) { "Main settings has no superclass" }
            val adapter = base.getMethod("getAdapter").returnType
            runCatching {
                val binder = SettingsBindingContract.find(base.declaredMethods, adapter, View::class.java)
                hook(binder) { chain ->
                    val result = chain.proceed()
                    val target = chain.thisObject
                    if (main.isInstance(target)) observe(target as ScrollView)
                    result
                }
            }.onFailure { reportFailure("NATIVE_SETTINGS_BINDER_FALLBACK", it) }
            val window = Class.forName(MAIN_WINDOW, false, loader)
            for (name in listOf("updateSettingView", "onThemeChanged")) {
                runCatching {
                    hook(window.getMethod(name)) { chain ->
                        val result = chain.proceed()
                        val root = chain.thisObject as View
                        refresh(root, updateTheme = true)
                        result
                    }
                }.onFailure { reportFailure("NATIVE_SETTINGS_REFRESH_SKIPPED", it) }
            }
            status = "已安装：夸克设置页顶部常驻入口"
            module.record(Log.INFO, ModuleMain.TAG, "NATIVE_SETTINGS_ENTRY_INSTALLED revision=2 style=host")
        } catch (error: Throwable) {
            for (handle in handles.asReversed()) {
                try {
                    handle.unhook()
                } catch (_: Throwable) {
                    // Continue rolling back the remaining entry hooks.
                }
            }
            handles.clear()
            status = "设置页入口未适配，仍可使用桌面备用入口"
            throw error
        }
    }

    private fun hook(member: Executable, action: (XposedInterface.Chain) -> Any?) {
        member.isAccessible = true
        handles += module.hook(member).setId("purequark.native_settings.${handles.size}")
            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
            .intercept { chain -> action(chain) }
    }

    private fun refresh(root: View, updateTheme: Boolean) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            root.post { refresh(root, updateTheme) }
            return
        }
        val queue = java.util.ArrayDeque<View>()
        queue.add(root)
        var visited = 0
        while (queue.isNotEmpty() && visited++ < 512) {
            val view = queue.removeFirst()
            if (view.javaClass.name == MAIN_VIEW && view is ScrollView) {
                observe(view, updateTheme)
                continue
            }
            if (view is ViewGroup) for (index in 0 until view.childCount) queue.add(view.getChildAt(index))
        }
    }

    private fun observe(scroll: ScrollView, updateTheme: Boolean = false) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            handler.post { observe(scroll, updateTheme) }
            return
        }
        if (!watched.containsKey(scroll)) {
            watched[scroll] = true
            val observer = ListObserver(scroll)
            scroll.addOnAttachStateChangeListener(observer)
            if (scroll.isAttachedToWindow) observer.onViewAttachedToWindow(scroll)
        }
        ensure(scroll, updateTheme)
    }

    private inner class ListObserver(scroll: ScrollView) : View.OnAttachStateChangeListener,
        ViewTreeObserver.OnGlobalLayoutListener {
        private val reference = WeakReference(scroll)
        private var tree: ViewTreeObserver? = null
        private var queued = false

        override fun onViewAttachedToWindow(view: View) {
            tree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
            tree = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(this) }
            queue()
        }

        override fun onViewDetachedFromWindow(view: View) {
            tree?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(this)
            tree = null
        }

        override fun onGlobalLayout() = queue()

        private fun queue() {
            if (queued) return
            val scroll = reference.get() ?: return
            queued = true
            scroll.post {
                queued = false
                if (scroll.isAttachedToWindow) ensure(scroll)
            }
        }
    }

    private fun ensure(scroll: ScrollView, updateTheme: Boolean = false) {
        try {
            val content = scroll.getChildAt(0) as? LinearLayout ?: return
            if (content.orientation != LinearLayout.VERTICAL) return
            var row: LinearLayout? = null
            for (index in content.childCount - 1 downTo 0) {
                val child = content.getChildAt(index)
                if (child.tag !is EntryRowState) continue
                if (row == null && child is LinearLayout) row = child else content.removeViewAt(index)
            }
            val height = scroll.javaClass.getMethod("getItemHeight").invoke(scroll) as Int
            check(height > 0) { "Native settings item height is unavailable" }
            if (row == null) {
                val template = findTemplate(content) ?: return
                row = createRow(scroll.context, template.javaClass)
                content.addView(row, 0, LinearLayout.LayoutParams(-1, height))
                if (!addedReported) {
                    addedReported = true
                    module.record(Log.INFO, ModuleMain.TAG, "NATIVE_SETTINGS_ENTRY_ADDED")
                }
            } else if (content.indexOfChild(row) != 0) {
                content.removeView(row)
                content.addView(row, 0, LinearLayout.LayoutParams(-1, height))
            }
            if (row.layoutParams.height != height) {
                row.layoutParams = row.layoutParams.apply { this.height = height }
            }
            style(row, updateTheme)
            status = "夸克设置页顶部入口已就绪"
        } catch (error: Throwable) {
            reportFailure("NATIVE_SETTINGS_ENTRY_RENDER_FAILED", error)
        }
    }

    private fun findTemplate(content: LinearLayout): LinearLayout? {
        for (index in 0 until content.childCount) {
            val row = content.getChildAt(index) as? LinearLayout ?: continue
            if (row.tag is EntryRowState || nativeTitle(row) == null) continue
            val supported = runCatching {
                nativeConstructor(row.javaClass)
                row.javaClass.getMethod("onThemeChanged")
                val item = row.javaClass.getMethod("getSettingItemView")
                View::class.java.isAssignableFrom(item.returnType)
            }.getOrDefault(false)
            if (supported) return row
        }
        return null
    }

    private fun nativeConstructor(type: Class<*>) = type.getConstructor(
        Context::class.java, Int::class.javaPrimitiveType,
        String::class.java, Boolean::class.javaPrimitiveType,
    )

    // Match the host's single-title row without obfuscated field names,
    // localized labels, fixed resource IDs or a fixed item class name.
    private fun nativeTitle(row: LinearLayout): TextView? {
        if (row.orientation != LinearLayout.HORIZONTAL || row.childCount != 3 ||
            row.getChildAt(0) !is ImageView
        ) return null
        val title = row.getChildAt(1) as? TextView ?: return null
        val trailing = row.getChildAt(2) as? ViewGroup ?: return null
        if (trailing.childCount != 1) return null
        val arrow = trailing.getChildAt(0) as? ImageView ?: return null
        return title.takeIf { it.maxLines == 1 && arrow.drawable != null }
    }

    private fun createRow(context: Context, type: Class<*>): LinearLayout {
        // Keep our row outside Quark's adapter and business click/status dispatch.
        val row = nativeConstructor(type).newInstance(context, View.NO_ID, ENTRY_TITLE, true) as LinearLayout
        val title = checkNotNull(nativeTitle(row)) { "Native settings row structure changed" }
        val icon = row.getChildAt(0) as ImageView
        // Module resource IDs must be resolved against the module APK.
        val info = ApplicationInfo(module.moduleApplicationInfo).apply {
            publicSourceDir = sourceDir
            splitPublicSourceDirs = splitSourceDirs
        }
        val resources = context.packageManager.getResourcesForApplication(info)
        val drawable = checkNotNull(resources.getDrawable(R.drawable.ic_module_settings, null)).mutate()
        row.tag = EntryRowState(icon, title, drawable, type.getMethod("onThemeChanged"))
        row.isFocusable = true
        row.contentDescription = ENTRY_TITLE
        style(row, updateTheme = false)
        row.setOnClickListener {
            val owner = activityOf(context) ?: activity.get()
            if (owner == null || owner.isFinishing || owner.isDestroyed) {
                Toast.makeText(context, "当前页面不可用，请重新进入设置页", Toast.LENGTH_SHORT).show()
            } else runCatching { ModuleSettingsDialog.show(owner, false) }
                .onFailure { reportFailure("NATIVE_SETTINGS_ENTRY_CLICK_FAILED", it) }
        }
        return row
    }

    private fun style(row: LinearLayout, updateTheme: Boolean) {
        val state = row.tag as EntryRowState
        if (updateTheme) state.onThemeChanged.invoke(row)
        // Host theme refresh reloads the left icon too. Restore only ours;
        // leave the real host arrow and title/layout styling intact.
        if (state.icon.drawable !== state.drawable) state.icon.setImageDrawable(state.drawable)
        if (state.icon.imageTintList != state.title.textColors) {
            state.icon.imageTintList = state.title.textColors
        }
    }

    private fun activityOf(context: Context): Activity? {
        var candidate = context
        repeat(16) {
            if (candidate is Activity) return candidate
            val base = (candidate as? ContextWrapper)?.baseContext ?: return null
            if (base === candidate) return null
            candidate = base
        }
        return null
    }

    private fun reportFailure(message: String, error: Throwable) {
        if (failedReported) return
        failedReported = true
        module.record(Log.WARN, ModuleMain.TAG, message, error)
    }

    private class EntryRowState(
        val icon: ImageView,
        val title: TextView,
        val drawable: Drawable,
        val onThemeChanged: Method,
    )

    companion object {
        private const val ENTRY_TITLE = "PureQuark 模块设置"
        private const val MAIN_VIEW = "com.ucpro.feature.setting.view.settingview.MainSettingView"
        private const val MAIN_WINDOW = "com.ucpro.feature.setting.view.window.MainSettingWindow"
        @Volatile var status = "设置页入口尚未初始化"
            private set
    }
}
