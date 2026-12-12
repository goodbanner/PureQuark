package com.purequark.app.feature.video.subtitle.ui

import android.os.Handler
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.core.view.isVisible
import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.feature.video.subtitle.locator.SubtitleUiTargets
import com.purequark.app.hook.ModuleMain
import java.lang.ref.WeakReference
import java.util.WeakHashMap

/** Original embedded adapter in the host scrollable level-two shell; no AI actions. */
internal class SubtitleTrackPicker(private val hooks: VideoHookGroup, private val ui: SubtitleUiTargets,
    private val main: Handler) {
    class Route(layer: Any, args: Array<Any?>) {
        private val layer = WeakReference(layer)
        private val args = args.map { if (it != null && !it.javaClass.isEnum && it !is Number) WeakReference(it) else it }
        fun current(): Boolean = (layer.get() as? View)?.isAttachedToWindow == true
        fun reopen(ui: SubtitleUiTargets): Boolean {
            val target = layer.get() ?: return false
            val values = args.map { if (it is WeakReference<*>) it.get() ?: return false else it }.toTypedArray()
            if ((target as? View)?.isAttachedToWindow != true) return false
            ui.showMain.invoke(target, *values)
            return true
        }
    }
    private val routes = WeakHashMap<View, Route>()
    private var active: WeakReference<View>? = null

    fun install() {
        hooks.hook(ui.showMain) { chain ->
            val result = chain.proceed()
            val layer = chain.thisObject
            if (layer != null) runCatching {
                val panel = layer.javaClass.declaredFields.single { it.type == ui.mainPanel }
                    .apply { isAccessible = true }.get(layer) as? View
                if (panel != null) routes[panel] = Route(layer, chain.args.toTypedArray())
            }.onFailure { event("ROUTE_FAILED", "type=${it.javaClass.simpleName}") }
            result
        }
    }

    fun open(panel: View, tracks: List<Any>, selected: Any?, secondary: Boolean,
        valid: () -> Boolean, sourceCurrent: () -> Boolean, chosen: (Any, Any) -> Boolean) {
        if (active?.get()?.isAttachedToWindow == true) return
        val route = routes[panel] ?: error("host_route_unresolved")
        check(route.current()) { "host_route_detached" }
        val shell = ui.newShell(panel.context)
        val oldController = ui.primary(panel)
        // A controller owned by the NEW panel: the old panel is destroyed by showLevel2Panel.
        val controller = ui.newController(shell, oldController)
        ui.style(shell, panel)
        val title = ui.view(shell, "tv_title") as TextView
        title.text = if (secondary) "副字幕" else "主字幕"
        val recycler = ui.view(shell, "recycler_view") as ViewGroup
        val confirm = ui.view(shell, "reselect_btn_confirm")
        // Keep the shell's CustomRecyclerView for its scrolling and drag arbitration.
        (confirm.parent as? View)?.visibility = View.GONE
        val pickerInline = ui.newInline(shell.context, controller, ui.panelTheme(panel))
        val adapter = ui.bind(pickerInline, tracks, selected)
        val more = ui.view(pickerInline, "rv_subtitle_inline_more")
        if (more.isVisible) {
            check(more.performClick()) { "host_expand_failed" }
        }
        check(ui.adapterCount(adapter) == tracks.size) { "host_expand_count_mismatch" }
        val setAdapter = recycler.javaClass.methods.single {
            it.name == "setAdapter" && it.parameterCount == 1
        }
        val listView = ui.view(pickerInline, "rv_subtitle_inline")
        // Detach the adapter from its temporary inline RecyclerView before transferring it.
        listView.javaClass.methods.single { it.name == "setAdapter" && it.parameterCount == 1 }.invoke(listView, null)
        setAdapter.invoke(recycler, adapter)
        val done = booleanArrayOf(false)
        ui.onSelect(adapter) { value ->
            if (done[0]) return@onSelect
            if (!valid()) {
                event("PICKER_STALE", "role=${if (secondary) "secondary" else "primary"}")
                ui.dismiss(shell)
                return@onSelect
            }
            runCatching {
                if (chosen(value, controller)) {
                    ui.selected(adapter, value)
                    event("CHOSEN", "role=${if (secondary) "secondary" else "primary"} index=${ui.trackIndex(value)}")
                    ui.dismiss(shell)
                }
            }.onFailure { event("CHOOSE_FAILED", "type=${it.javaClass.simpleName}") }
        }
        // Insets, orientation, theme, drag handle and attachment all run in host code.
        ui.show(panel, shell)
        active = WeakReference(shell)
        val originalClose = ui.closeCallback(shell)
        var restore = false
        ui.dismissListener(shell) {
            if (!done[0]) {
                done[0] = true
                restore = true
                originalClose()
            }
        }
        shell.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) = Unit
            override fun onViewDetachedFromWindow(v: View) {
                active = null
                if (!restore) done[0] = true
                // Reopen only for our explicit close; source switch/rotation must not reopen a stale panel.
                if (restore && sourceCurrent()) main.post {
                    if (sourceCurrent()) runCatching { route.reopen(ui) }
                        .onFailure { event("RETURN_FAILED", "type=${it.javaClass.simpleName}") }
                }
                shell.removeOnAttachStateChangeListener(this)
            }
        })
        event("PICKER", "role=${if (secondary) "secondary" else "primary"} tracks=${tracks.size} expanded=true adapter=host shell=host")
    }

    private fun event(name: String, value: String) = hooks.module.record(Log.INFO, ModuleMain.TAG, "SUBTITLE_UI_$name $value")
}
