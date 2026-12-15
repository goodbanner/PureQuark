package com.purequark.app.debug.browser.messaging.lifecycle.nativeprobe

/** Compare opaque SDK routes and native tuples without assigning meanings to integer slots. */
internal class NativeRouteLedger(private val report: (String, String) -> Unit) {
    private data class Document(val route: String, val tuple: List<Int>, val path: String, val phase: Int, val number: Int)
    private val documents = linkedMapOf<String, Document>()
    private val routes = linkedMapOf<String, Int>()
    private val repeated = mutableSetOf<String>()
    private val frames = mutableSetOf<Triple<Int, Int, Int>>()
    private var phase = 0
    private var messages = 0
    private var rejected = 0
    private var failures = 0
    private var repeats = 0
    private var unstable = 0
    private var unavailable = 0
    private var controls = 0
    private val controlRoutes = mutableSetOf<String>()

    fun boundary(next: Int) { phase = next }
    fun frame(created: Boolean, generation: Int, pair: Pair<Int, Int>) {
        val key = Triple(generation, pair.first, pair.second)
        if (created) { if (frames.size < 128) frames += key } else frames -= key
    }
    fun unavailable() { unavailable++; report("UNAVAILABLE", "world=isolated bridgeAccessible=false") }
    fun failure(kind: String) { failures++; report("ERROR", "reason=$kind") }
    fun observe(document: String, stage: String, path: String?, snapshot: NativeRouteBridge.Snapshot, tuple: List<Int>?) {
        if (++messages > 64 || stage !in setOf("first", "repeat", "main_control") || !Regex("[a-f0-9]{32}").matches(document) ||
            path !in setOf("twin", "twin_top") || tuple == null || tuple.size != 4) {
            rejected++; report("REJECT", "reason=callback_contract"); return
        }
        if (!snapshot.stable) unstable++
        if (stage == "main_control") {
            controls++; controlRoutes += snapshot.id
            report("CONTROL", "world=main routeAvailable=true stable=${snapshot.stable} " +
                "pairSlotCandidates=${candidates(tuple).joinToString(",").ifEmpty { "none" }} binding=unproven")
            return
        }
        val previous = documents[document]
        if (previous != null) {
            if (stage != "repeat" || previous.route != snapshot.id || previous.tuple != tuple || !repeated.add(document)) {
                rejected++; report("REJECT", "reason=document_route_changed")
            } else { repeats++; report("REPEAT", "document=${previous.number} route=${routes[snapshot.id]} stable=true") }
            return
        }
        if (stage != "first" || documents.size >= 12 || routes.size >= 12) { rejected++; return }
        val route = routes.getOrPut(snapshot.id) { routes.size + 1 }
        val entry = Document(snapshot.id, tuple, checkNotNull(path), phase, documents.size + 1)
        documents[document] = entry
        val candidates = candidates(tuple)
        report("DOCUMENT", "phase=$phase document=${entry.number} route=$route path=$path " +
            "stable=${snapshot.stable} nativeCallback=true pairSlotCandidates=${candidates.joinToString(",").ifEmpty { "none" }} binding=unproven")
    }
    fun summary() {
        val initial = documents.values.filter { it.phase == 5 && it.path == "twin" }
        val reload = documents.values.filter { it.phase == 6 && it.path == "twin" }
        val firstRoutes = initial.map { it.route }.toSet()
        val newRoutes = reload.map { it.route }.toSet()
        val all = documents.values.toList()
        val commonSlots = all.map { candidates(it.tuple).toSet() }.reduceOrNull { a, b -> a intersect b }.orEmpty()
        val distinct = initial.size == 2 && firstRoutes.size == 2
        val pass = documents.size == 5 && reload.size == 2 && distinct && repeats == 5 &&
            failures == 0 && rejected == 0 && unstable == 0 && unavailable == 0
        report("RESULT", "routeObservationPassed=$pass documents=${documents.size} routes=${routes.size} repeats=$repeats rejected=$rejected failures=$failures " +
            "unstable=$unstable unavailable=$unavailable mainControls=$controls mainRoutes=${controlRoutes.size} " +
            "initialChildren=${initial.size} reloadChildren=${reload.size} distinctSameUrl=$distinct " +
            "routeOverlapAfterReload=${(firstRoutes intersect newRoutes).size} commonPairSlotCandidates=${commonSlots.sorted().joinToString(",").ifEmpty { "none" }} " +
            "nativeFrameDocumentBinding=false automaticInvalidation=false tampermonkey=not_tested")
    }
    fun clear() { documents.clear(); routes.clear(); repeated.clear(); frames.clear(); controlRoutes.clear() }
    private fun candidates(tuple: List<Int>): List<String> = buildList {
        for (first in tuple.indices) for (second in tuple.indices) if (first != second)
            for (frame in frames) if (tuple[first] == frame.second && tuple[second] == frame.third)
                add("g${frame.first}:$first:$second")
    }
}
