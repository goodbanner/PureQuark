package com.purequark.app.feature.popup

import com.purequark.app.compat.aot.AotPlan
import com.purequark.app.compat.aot.DartSnapshot

/** Each rule is discovered and rejected independently; addresses are never version constants. */
internal object PopupAotPatch {
    data class Result(val expectedSha: String, val applied: Set<String>, val rejected: Set<String>)
    fun discover(snapshot: DartSnapshot, onRejected: (String, Exception) -> Unit = { _, _ -> }): AotPlan {
        val groups = mutableListOf<AotPlan.Group>()
        val rejected = linkedSetOf<String>()
        for (rule in PopupRules.Rule.entries.filter { it.backend == PopupRules.Backend.AOT }) {
            try {
                groups += if (rule == PopupRules.Rule.DRIVE_DEVICE_LIMIT) DeviceLimitPopupPatch.locate(snapshot)
                else MarketingPopupPatch.locate(snapshot, rule)
            } catch (error: Exception) {
                rejected += rule.key
                onRejected(rule.key,error)
            }
        }
        return AotPlan("", groups, rejected)
    }
    fun rule(s: DartSnapshot, rule: PopupRules.Rule, functions: List<DartSnapshot.Function>,
             changes: List<Pair<Int, Int>>): AotPlan.Group {
        check(changes.isNotEmpty() && changes.map { it.first }.distinct().size == changes.size)
        val words = functions.flatMap { f ->
            (f.entry until s.end(f.entry) step 4).map { AotPlan.Word(it, s.word(it)) }
        }.associateBy { it.offset }.toMutableMap()
        for ((pc, replacement) in changes) {
            check(pc in words) { "Popup change outside verified functions" }
            words[pc] = AotPlan.Word(pc, s.word(pc), replacement)
        }
        return AotPlan.Group(rule.key, words.values.sortedBy { it.offset }).also { check(it.valid(s.bytes)) }
    }
}
