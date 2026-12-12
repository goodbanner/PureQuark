package com.purequark.app.feature.video.subtitle.ui

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.os.Handler
import android.text.SpannableStringBuilder
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.CompoundButton
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.doOnAttach
import com.purequark.app.feature.video.VideoHookGroup
import com.purequark.app.feature.video.subtitle.SubtitleSession
import com.purequark.app.feature.video.subtitle.locator.SubtitleUiTargets
import com.purequark.app.hook.ModuleMain
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.util.WeakHashMap

/** Changes only the embedded section. Other subtitle sections and the host switch stay intact. */
internal class SubtitlePanelHook(private val hooks: VideoHookGroup, private val ui: SubtitleUiTargets,
                                 private val session: SubtitleSession, private val main: Handler) {
    private val picker = SubtitleTrackPicker(hooks, ui, main)
    private val bindings = WeakHashMap<ViewGroup, WeakReference<Binding>>()
    private val originalSwitches = WeakHashMap<View, WeakReference<Binding>>()
    private val switchHooks = mutableSetOf<Class<*>>()
    private var samples = 0

    fun install() {
        picker.install()
        hooks.hook(ui.player.panel) { chain ->
            val result = chain.proceed()
            val inline = chain.thisObject as? ViewGroup
            val tracks = (chain.getArg(0) as? List<*>)?.filterNotNull().orEmpty()
            val selected = chain.getArg(1)
            if (inline != null) main.post { awaitAttachment(inline, tracks, selected) }
            result
        }
        hooks.hook(ui.update) { chain ->
            val result = chain.proceed()
            val inline = chain.thisObject as? ViewGroup
            val selected = chain.getArg(0)
            if (inline != null) main.post {
                runCatching { bindings[inline]?.get()?.updateSelection(selected) }
                    .onFailure { event("SELECTION_FAILED", "type=${it.javaClass.simpleName}") }
            }
            result
        }
        hooks.hook(ui.themeChanged) { chain ->
            val result = chain.proceed()
            val panel = chain.thisObject
            if (panel?.javaClass == ui.mainPanel) main.post {
                bindings.values.mapNotNull { it.get() }.filter { it.panel === panel }.forEach { binding ->
                    runCatching { binding.refresh() }.onFailure { event("THEME_FAILED", "type=${it.javaClass.simpleName}") }
                }
            }
            result
        }
        hooks.hook(ui.select) { chain ->
            val value = chain.getArg(0)
            val result = chain.proceed()
            if (value != null) main.post {
                runCatching {
                    val index = ui.trackIndex(value)
                    bindings.values.mapNotNull { it.get() }.forEach { binding ->
                        binding.tracks.firstOrNull { ui.trackIndex(it) == index }?.let(binding::updateSelection)
                    }
                }.onFailure { event("SELECTION_FAILED", "type=${it.javaClass.simpleName}") }
            }
            result
        }
        session.onChanged = { main.post { refresh() } }
    }

    private fun awaitAttachment(inline: ViewGroup, tracks: List<Any>, selected: Any?) {
        if (samples++ < 8) event("RENDER", "attached=${inline.isAttachedToWindow} parent=${inline.parent != null} tracks=${tracks.size}")
        inline.doOnAttach { decorate(inline, tracks, selected) }
    }

    private fun decorate(inline: ViewGroup, tracks: List<Any>, selected: Any?) {
        if (!inline.isAttachedToWindow) return
        val panel = generateSequence(inline.parent) { it.parent }.filterIsInstance<View>()
            .firstOrNull { ui.mainPanel.isInstance(it) }
        if (panel == null) {
            if (samples <= 8) event("BIND_SKIPPED", "reason=host_panel_ancestor_missing")
            return
        }
        runCatching {
            bindings[inline]?.get()?.update(tracks, selected)
                ?: Binding(panel, inline, tracks, selected).also { binding ->
                    bindings[inline] = WeakReference(binding)
                    binding.attach()
                }
        }.onFailure { bindError ->
            runCatching { bindings.remove(inline)?.get()?.rollback() }
                .onFailure { rollbackError -> event("ROLLBACK_FAILED", "type=${rollbackError.javaClass.simpleName}") }
            event("BIND_FAILED", "type=${bindError.javaClass.simpleName}")
        }
    }

    private fun refresh() {
        bindings.values.mapNotNull { it.get() }.forEach { binding ->
            runCatching { binding.refresh() }.onFailure { refreshError ->
                runCatching { binding.rollback() }.onFailure { rollbackError ->
                    event("ROLLBACK_FAILED", "type=${rollbackError.javaClass.simpleName}")
                }
                event("REFRESH_FAILED", "type=${refreshError.javaClass.simpleName}")
            }
        }
    }
    private fun armHostSwitch(view: View) {
        if (!switchHooks.add(view.javaClass)) return
        val method = view.javaClass.getMethod("setSelectedStatus", java.lang.Boolean.TYPE)
        hooks.hook(method) { chain ->
            val result = chain.proceed()
            val owner = chain.thisObject as? View
            if (owner != null && originalSwitches[owner]?.get() != null && chain.getArg(0) == false)
                main.post { session.stop("host_show_subtitles_off") }
            result
        }
    }

    private inner class Binding(val panel: View, val inline: ViewGroup, var tracks: List<Any>, var primary: Any?) {
        val header = ui.view(inline, "tv_subtitle_internal") as TextView
        val list = ui.view(inline, "rv_subtitle_inline")
        val more = ui.view(inline, "rv_subtitle_inline_more")
        val parent = header.parent as ViewGroup
        val headerPosition = parent.indexOfChild(header)
        val headerParams: ViewGroup.LayoutParams = checkNotNull(header.layoutParams)
        val headerRow = LinearLayout(inline.context).apply { gravity = Gravity.CENTER_VERTICAL }
        val switchLabel = TextView(inline.context)
        val originalSwitch = ui.view(panel, "switch_subtitle")
        val switch = originalSwitch.javaClass.getConstructor(Context::class.java, android.util.AttributeSet::class.java)
            .newInstance(inline.context, null) as View
        val setChecked: Method = switch.javaClass.getMethod("setSelectedStatus", java.lang.Boolean.TYPE)
        val getChecked: Method = switch.javaClass.getMethod("getSelectStatus")
        val setListener: Method = switch.javaClass.getMethod("setOnCheckedChangeListener", CompoundButton.OnCheckedChangeListener::class.java)
        val rows = LinearLayout(inline.context).apply { orientation = LinearLayout.VERTICAL }
        var second: Any? = null
        var ready = false
        var savedList = list.visibility
        var savedMore = more.visibility
        var changing = false
        var version = 0
        private val attached = object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { main.post {
                runCatching { refresh() }.onFailure { event("REATTACH_FAILED", "type=${it.javaClass.simpleName}") }
            } }
            override fun onViewDetachedFromWindow(v: View) = Unit
        }

        fun attach() {
            check(parent is LinearLayout) { "host_header_container_changed" }
            primary = primary?.takeIf { selected -> tracks.any { ui.trackIndex(it) == ui.trackIndex(selected) } }
            session.bind(primary?.let(ui::trackIndex), tracks.map(ui::trackIndex).toSet())
            second = tracks.firstOrNull { ui.trackIndex(it) == session.secondary }
            parent.removeView(header)
            headerRow.addView(header, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            copyText(header, switchLabel)
            switchLabel.text = "双语字幕"
            headerRow.addView(switchLabel, LinearLayout.LayoutParams(-2, -2))
            headerRow.addView(switch, LinearLayout.LayoutParams(-2, -2).apply { marginStart =
                (originalSwitch.layoutParams as? ViewGroup.MarginLayoutParams)?.marginStart ?: 0 })
            parent.addView(headerRow, headerPosition, headerParams)
            inline.addView(rows, inline.indexOfChild(list) + 1, ViewGroup.LayoutParams(-1, -2))
            inline.addOnAttachStateChangeListener(attached)
            originalSwitches[originalSwitch] = WeakReference(this)
            armHostSwitch(originalSwitch)
            switch.setOnClickListener {
                runCatching { setChecked.invoke(switch, getChecked.invoke(switch) != true) }
                    .onFailure { error -> switchFailure(error) }
            }
            switchLabel.setOnClickListener { switch.performClick() }
            // Host passes a null CompoundButton despite the SDK's non-null annotation.
            setListener.invoke(switch, SubtitleSwitchListener { checked ->
                if (!changing) {
                    runCatching { changeChecked(checked) }.onFailure { error -> switchFailure(error) }
                }
            })
            ready = true
            refresh()
            event("BOUND", "tracks=${tracks.size} switch=host rows=host_items")
        }

        private fun changeChecked(checked: Boolean) {
            event("SWITCH", "revision=3 checked=$checked")
            if (!checked) { session.stop("switch_off"); refresh(); return }
            val host = activity(inline.context)
            if (host == null) { syncSwitch(false); return }
            val secondary = second
            savedList = list.visibility
            savedMore = more.visibility
            if (primary == null || secondary == null) {
                session.beginMode()
                refresh()
            } else session.enable(host, ui.trackIndex(checkNotNull(primary)), ui.trackIndex(secondary)) { refresh() }
        }

        private fun switchFailure(error: Throwable) {
            var cause = error
            repeat(4) {
                val wrapped = cause as? java.lang.reflect.InvocationTargetException
                cause = wrapped?.targetException ?: cause
            }
            // Do not log exception messages: host exceptions may contain media details.
            event("SWITCH_FAILED", "revision=3 type=${cause.javaClass.simpleName}")
            runCatching { session.stop("switch_callback_failed"); syncSwitch(false); refresh() }
                .onFailure { restoreError -> event("SWITCH_RESTORE_FAILED", "type=${restoreError.javaClass.simpleName}") }
        }

        fun update(values: List<Any>, selected: Any?) {
            tracks = values
            savedMore = more.visibility
            updateSelection(selected)
        }
        fun updateSelection(selected: Any?) {
            val current = selected?.takeIf { value -> tracks.any { ui.trackIndex(it) == ui.trackIndex(value) } }
            if (primary?.let(ui::trackIndex) != current?.let(ui::trackIndex)) version++
            primary = current
            session.bind(primary?.let(ui::trackIndex), tracks.map(ui::trackIndex).toSet())
            refresh()
        }
        fun refresh() {
            if (!ready || !inline.isAttachedToWindow) return
            val primaryIndex = primary?.let(ui::trackIndex)
            second = tracks.firstOrNull { ui.trackIndex(it) == session.secondary }
                ?: second?.let { old -> tracks.firstOrNull { ui.trackIndex(it) == ui.trackIndex(old) } }
                        ?: session.defaultSecondary(primaryIndex, tracks.map(ui::trackIndex).toSet())?.let { index -> tracks.firstOrNull { ui.trackIndex(it) == index } }
                        ?: tracks.firstOrNull { ui.trackIndex(it) != primaryIndex }
            syncSwitch(session.enabled)
            copyText(header, switchLabel)
            rows.removeAllViews()
            if (session.enabled) {
                list.visibility = View.GONE; more.visibility = View.GONE; rows.visibility = View.VISIBLE
                addRow(false, primary)
                addRow(true, second)
            } else {
                list.visibility = savedList; more.visibility = savedMore; rows.visibility = View.GONE
            }
        }

        private fun addRow(secondary: Boolean, selected: Any?) {
            val value = selected ?: tracks.firstOrNull() ?: return
            val row = ui.newRow(inline.context, ui.inlineOwner(inline), panel, value)
            row.text = SpannableStringBuilder(if (secondary) "副字幕" else "主字幕")
                .append("    ").append(if (selected == null) "请选择" else row.text)
            rows.addView(row, LinearLayout.LayoutParams(row.layoutParams).apply {
                (row.layoutParams as? ViewGroup.MarginLayoutParams)?.let { topMargin = it.topMargin; bottomMargin = it.bottomMargin }
            })
            row.setOnClickListener {
                val generation = version
                val sourceGeneration = session.sourceGeneration
                runCatching {
                    picker.open(panel, tracks.toList(), selected, secondary,
                        valid = { generation == version && session.sourceGeneration == sourceGeneration },
                        sourceCurrent = { session.sourceGeneration == sourceGeneration },
                        chosen = { track, controller -> choose(track, controller, secondary) })
                }.onFailure {
                    event("PICKER_FAILED", "type=${it.javaClass.simpleName}")
                    Toast.makeText(inline.context, "原生字幕列表暂不可用，请导出 SUBTITLE_UI 日志", Toast.LENGTH_LONG).show()
                }
            }
        }
        private fun choose(track: Any, controller: Any, secondary: Boolean): Boolean {
            val other = if (secondary) primary else second
            if (other != null && ui.trackIndex(other) == ui.trackIndex(track)) {
                Toast.makeText(inline.context, "主字幕和副字幕请选择不同的轨道", Toast.LENGTH_SHORT).show()
                return false
            }
            val host = activity(inline.context) ?: return false
            // Validate supported formats before changing the native primary track.
            if (!session.supports(ui.trackIndex(track), asSecondary = secondary)) {
                Toast.makeText(host, "副字幕支持 SubRip 和 mov_text，主字幕需要文字轨道", Toast.LENGTH_LONG).show()
                return false
            }
            if (secondary) { second = track; session.chooseSecondary(ui.trackIndex(track)) }
            val second = second ?: return false
            if (secondary) {
                primary?.let { first -> session.enable(host, ui.trackIndex(first), ui.trackIndex(second)) { refresh() } }
            } else {
                // Wait for the actual Apollo selection callback before rearming the second track.
                primary = track
                session.changePrimary(host, ui.trackIndex(track), ui.trackIndex(second)) {
                    ui.select.invoke(controller, track, false, null)
                }
            }
            return true
        }
        private fun syncSwitch(value: Boolean) {
            changing = true
            try { setChecked.invoke(switch, value) } finally { changing = false }
        }
        fun rollback() {
            bindings.remove(inline)
            ready = false
            setListener.invoke(switch, null)
            inline.removeOnAttachStateChangeListener(attached)
            inline.removeView(rows)
            headerRow.removeView(header)
            parent.removeView(headerRow)
            if (header.parent == null) parent.addView(header, headerPosition.coerceAtMost(parent.childCount), headerParams)
            list.visibility = savedList; more.visibility = savedMore
        }
    }
    private fun copyText(from: TextView, to: TextView) {
        to.setTextSize(TypedValue.COMPLEX_UNIT_PX, from.textSize)
        to.typeface = from.typeface
        to.setTextColor(from.textColors)
        to.letterSpacing = from.letterSpacing
        to.includeFontPadding = from.includeFontPadding
    }
    private fun activity(context: Context): Activity? {
        var current = context
        repeat(12) {
            if (current is Activity) return current
            val next = (current as? ContextWrapper)?.baseContext ?: return null
            if (next === current) return null
            current = next
        }
        return null
    }
    private fun event(name: String, value: String) = hooks.module.record(Log.INFO, ModuleMain.TAG, "SUBTITLE_UI_$name $value")
}
