package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

import android.util.Log
import com.purequark.app.debug.ModuleLog
import java.util.IdentityHashMap

/** Separate hook dispatch, exact ownership, fixture paths and unproven document binding. */
internal class NativeLifecycleReport(private val classify: (String) -> String?) {
    private val counts = mutableMapOf<String, Int>()
    private val dispatches = mutableMapOf<String, Int>()
    private val frames = mutableMapOf<Triple<Int, Int, Int>, Int>()
    private val navigationObjects = IdentityHashMap<Any, Int>()
    private val frameObjects = IdentityHashMap<Any, Int>()
    private val receivers = IdentityHashMap<Any, Int>()
    private val starts = IdentityHashMap<Any, Int>()
    private var finishesWithoutStart = 0
    private var generationChanges = 0
    private var deletesWithoutCreate = 0
    private var sequence = 0
    private var phase = 0
    private var emitted = 0
    private var dropped = 0
    private var errors = 0

    fun installed(proxy: List<String>, navigation: List<String>) = log("INSTALLED",
        "proxyCallbacks=${proxy.sorted().joinToString(",")} navigationCallbacks=${navigation.sorted().joinToString(",")} ownership=object_identity mutation=none")
    fun event(name: String, subject: Any?, urls: List<String> = emptyList(), pair: Pair<Int, Int>? = null,
        frameObject: Boolean = false, receiver: Any? = null, depth: Int = 0, generation: Int = 0) {
        val key = "g$generation.$name"
        counts[key] = (counts[key] ?: 0) + 1
        val objects = if (frameObject) frameObjects else navigationObjects
        val number = if (subject == null) 0 else objects[subject] ?: (++sequence).also { objects[subject] = it }
        val source = if (receiver == null) 0 else receivers[receiver] ?: (++sequence).also { receivers[receiver] = it }
        if (name == "didStart" && subject != null) starts[subject] = generation
        val observedStart = if (name == "didFinish") subject?.let(starts::get) else null
        if (name == "didFinish") {
            if (observedStart == null) finishesWithoutStart++
            else if (observedStart != generation) generationChanges++
        }
        val frameKey = pair?.let { Triple(generation, it.first, it.second) }
        val createdObserved = frameKey?.let { frames.containsKey(it) } ?: false
        if (name == "renderFrameDeleted" && !createdObserved) deletesWithoutCreate++
        val nativeFrame = frameKey?.let { frames.getOrPut(it) { ++sequence } } ?: 0
        val paths = urls.mapNotNull(classify).distinct().sorted().joinToString(",").ifEmpty { "none" }
        log("EVENT", "phase=$phase callback=$name generation=$generation object=$number receiver=$source depth=$depth frame=$nativeFrame pathCandidates=$paths startGeneration=${observedStart ?: 0} createObserved=$createdObserved binding=unproven")
        if (name == "renderFrameDeleted") frameKey?.let { frames.remove(it) }
        if (name == "clearNativePtr") subject?.let { frameObjects.remove(it) }
        if (name == "release") subject?.let { navigationObjects.remove(it); receivers.remove(it); starts.remove(it) }
    }
    @Synchronized
    fun dispatch(name: String, disposition: String) {
        val key = "$name.$disposition"
        dispatches[key] = (dispatches[key] ?: 0) + 1
    }
    fun ownership(facts: String) = log("OWNER", "phase=$phase $facts scope=dedicated_sdk diagnosticOnly=true")
    @Synchronized
    fun boundary(next: Int) {
        log("BOUNDARY", "phase=$phase next=$next counts=${tally(counts)} dispatch=${tally(dispatches)} trackedFrames=${frames.size} finishesWithoutStart=$finishesWithoutStart deletesWithoutCreate=$deletesWithoutCreate expectation=fixture_only")
        counts.clear(); dispatches.clear(); phase = next
    }
    @Synchronized
    fun error() { errors++; log("ERROR", "phase=$phase reason=observation_failure") }
    @Synchronized
    fun closed(unhooked: Boolean, owners: String) {
        log("RESULT", "lastPhase=$phase counts=${tally(counts)} dispatch=${tally(dispatches)} observationErrors=$errors dropped=$dropped unhooked=$unhooked " +
            "$owners finishesWithoutStart=$finishesWithoutStart generationChanges=$generationChanges deletesWithoutCreate=$deletesWithoutCreate nativeFrameDocumentBinding=false automaticInvalidation=false tampermonkey=not_tested")
        counts.clear(); dispatches.clear(); frames.clear(); navigationObjects.clear(); frameObjects.clear(); receivers.clear(); starts.clear()
    }
    private fun tally(values: Map<String, Int>): String =
        values.toSortedMap().map { "${it.key}:${it.value}" }.joinToString(",").ifEmpty { "none" }
    @Synchronized
    private fun log(stage: String, facts: String) {
        if (stage != "RESULT" && ++emitted > 260) { dropped++; return }
        val line = "BROWSER_NATIVE_LIFECYCLE_$stage revision=5 $facts"
        Log.i("PureQuark", line); ModuleLog.write(Log.INFO, line)
    }
}
