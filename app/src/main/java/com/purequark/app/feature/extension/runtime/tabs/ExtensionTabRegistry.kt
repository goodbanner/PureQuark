package com.purequark.app.feature.extension.runtime.tabs

import org.json.JSONArray
import org.json.JSONObject
import java.net.URI
import java.util.UUID

/** Host-assigned top-frame epochs; no renderer/subframe identity is inferred from a URL. */
internal class ExtensionTabRegistry(private val report: (String) -> Unit = {}) {
    private data class Entry(val id: Int, var url: String, var title: String, var active: Boolean,
                             var status: String, var document: String?, var generation: Long = 0, var duplicateFinishes: Long = 0)
    private val entries = linkedMapOf<Int, Entry>()
    private var serial = 0
    private var sequence = 0L
    private val events = ArrayDeque<JSONObject>()
    private val owners = mutableMapOf<Int, String>()
    @Synchronized fun own(id: Int, extension: String?) { if (extension == null) owners.remove(id) else owners[id] = extension }
    @Synchronized fun get(id: Int, extension: String): JSONObject? = entries[id]?.takeIf { it.url.isNotEmpty() && (owners[id] == null || owners[id] == extension) }?.let(::json)
    @Synchronized fun navigation(name: String, details: JSONObject) { emit(name, JSONArray().put(details)) }

    @Synchronized fun create(): Int = (++serial).also { id ->
        entries[id] = Entry(id, "", "", false, "loading", null)
        report("TRACKED tab=$id frame=top")
    }
    @Synchronized fun update(id: Int, url: String, title: String, active: Boolean, privateMode: Boolean) {
        val item = entries[id] ?: return
        val safe = if (privateMode) "" else publicUrl(url).orEmpty()
        if (safe.isEmpty() && item.url.isNotEmpty()) emit("tabs.onRemoved", JSONArray().put(id).put(JSONObject().put("windowId", 1).put("isWindowClosing", false)))
        if (safe != item.url) { item.document = null; item.generation++; item.status = "loading" }
        val safeTitle = if (safe.isEmpty()) "" else title.take(512)
        val changed = item.url != safe || item.title != safeTitle || item.active != active
        val wasActive = item.active
        if (active) entries.values.filter { it.id != id }.forEach { it.active = false }
        item.url = safe; item.title = safeTitle; item.active = active && safe.isNotEmpty()
        if (changed && safe.isNotEmpty()) emit("tabs.onUpdated", JSONArray().put(id).put(JSONObject().put("url", safe)).put(json(item)))
        if (item.active && !wasActive) emit("tabs.onActivated", JSONArray().put(JSONObject().put("tabId", id).put("windowId", 1)))
    }
    @Synchronized fun invalidate(id: Int, reason: String) {
        val item = entries[id] ?: return
        item.document = null; item.generation++; item.status = "loading"
        report("INVALIDATED tab=$id generation=${item.generation} reason=$reason frame=top")
        if (item.url.isNotEmpty()) emit("tabs.onUpdated", JSONArray().put(id).put(JSONObject().put("status", "loading")).put(json(item)))
    }
    @Synchronized fun finished(id: Int, url: String) {
        val item = entries[id] ?: return
        if (publicUrl(url) != item.url || item.url.isEmpty()) return
        if (item.status == "complete" && item.document != null) {
            item.duplicateFinishes++
            if (item.duplicateFinishes == 1L || item.duplicateFinishes % 100 == 0L)
                report("FINISH_DUPLICATE tab=$id generation=${item.generation} suppressed=${item.duplicateFinishes} frame=top")
            return
        }
        item.duplicateFinishes = 0
        if (item.document == null) item.document = UUID.randomUUID().toString()
        item.status = "complete"
        emit("tabs.onUpdated", JSONArray().put(id).put(JSONObject().put("status", "complete")).put(json(item)))
        report("DOCUMENT tab=$id generation=${item.generation} frame=top binding=host_epoch nativeFrame=false")
    }
    @Synchronized fun remove(id: Int) {
        val item = entries.remove(id) ?: return
        if (item.url.isNotEmpty()) emit("tabs.onRemoved", JSONArray().put(id).put(JSONObject().put("windowId", 1).put("isWindowClosing", false)))
        owners.remove(id)
        report("REMOVED tab=$id frame=top")
    }
    @Synchronized fun matches(id: Int, document: String): Boolean = entries[id]?.let {
        it.document != null && it.document == document && it.url.isNotEmpty()
    } == true
    @Synchronized fun snapshot(after: Long = sequence, extension: String? = null): JSONObject = JSONObject()
        .put("sequence", sequence).put("tabs", JSONArray(entries.values.filter { it.url.isNotEmpty() && (owners[it.id] == null || owners[it.id] == extension) }.map(::json)))
        .put("events", JSONArray(events.filter { it.getLong("sequence") > after && (!it.has("extension") || it.optString("extension") == extension) }))
        .put("gap", events.firstOrNull()?.getLong("sequence")?.let { after < it - 1 } ?: false)
        .put("scope", "top_frame_only")
    private fun emit(name: String, args: JSONArray) {
        val event = JSONObject().put("sequence", ++sequence).put("name", name).put("args", args)
        val id = if (name.startsWith("webNavigation.") || name.startsWith("webRequest.") || name == "tabs.onActivated") args.optJSONObject(0)?.optInt("tabId") else args.optInt(0, -1)
        owners[id]?.let { event.put("extension", it) }
        events += event
        while (events.size > 128) events.removeFirst()
    }
    private fun json(item: Entry): JSONObject = JSONObject().put("id", item.id).put("windowId", 1)
        .put("index", entries.keys.indexOf(item.id)).put("url", item.url).put("title", item.title)
        .put("active", item.active).put("highlighted", item.active).put("incognito", false)
        .put("status", item.status).put("documentId", item.document ?: JSONObject.NULL)
        .put("generation", item.generation)
    private fun publicUrl(value: String): String? = runCatching {
        val uri = URI(value)
        value.takeIf { (uri.scheme?.lowercase() in setOf("http", "https") || uri.scheme == "chrome-extension") && uri.host != null && uri.rawUserInfo == null }
    }.getOrNull()
}
