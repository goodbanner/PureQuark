package com.purequark.app.feature.popup

import com.purequark.app.config.ModuleSettings
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Shared executor for independently selected, version-pinned Dart popup rules. */
internal object PopupAotPatch {
    data class Guard(val offset: Int, val expected: Int)
    data class Change(val offset: Int, val expected: Int, val replacement: Int)
    data class RulePatch(
        val rule: PopupRules.Rule,
        val guards: List<Guard>,
        val changes: List<Change>,
    )
    data class Result(
        val expectedSha: String,
        val applied: Set<String>,
        val rejected: Set<String>,
    )

    private val patches = listOf(DeviceLimitPopupPatch.patch) + MarketingPopupPatch.patches

    /** The caller has already checked the APK, engine and entry-only library digest. */
    fun apply(bytes: ByteArray, settings: ModuleSettings.Snapshot, baseSha: String): Result {
        val requested = patches.filter { settings.blocks(it.rule) }
        if (requested.isEmpty()) return Result(baseSha, emptySet(), emptySet())
        val requestedKeys = requested.mapTo(linkedSetOf()) { it.rule.key }
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        fun inBounds(offset: Int): Boolean = offset >= 0 && offset % 4 == 0 &&
                offset <= bytes.size - Int.SIZE_BYTES

        // Preflight the complete manifest, including disabled rules, for accidental overlap.
        val allChanges = patches.flatMap { it.changes }
        val aotRules = PopupRules.Rule.entries.filter { it.backend == PopupRules.Backend.AOT }.toSet()
        if (patches.map { it.rule }.toSet() != aotRules ||
            patches.map { it.rule }.distinct().size != patches.size ||
            allChanges.map { it.offset }.distinct().size != allChanges.size ||
            allChanges.any { !inBounds(it.offset) } ||
            patches.any { it.changes.isEmpty() || it.guards.any { guard -> !inBounds(guard.offset) } }
        ) return Result(baseSha, emptySet(), requestedKeys)

        // Validate before any write: guards for adjacent rules may share original instructions.
        val (accepted, rejected) = requested.partition { patch ->
            patch.guards.all { buffer.getInt(it.offset) == it.expected } &&
                    patch.changes.all { buffer.getInt(it.offset) == it.expected }
        }
        val changes = accepted.flatMap { it.changes }.sortedBy { it.offset }
        val rejectedKeys = rejected.mapTo(linkedSetOf()) { it.rule.key }
        if (changes.isEmpty()) return Result(baseSha, emptySet(), rejectedKeys)

        // Predict the digest from untouched input slices and declared replacements.
        // This handles every switch combination without maintaining 2^N digest constants.
        val digest = MessageDigest.getInstance("SHA-256")
        val word = ByteBuffer.allocate(Int.SIZE_BYTES).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 0
        for (change in changes) {
            digest.update(bytes, cursor, change.offset - cursor)
            word.putInt(0, change.replacement)
            digest.update(word.array())
            cursor = change.offset + Int.SIZE_BYTES
        }
        digest.update(bytes, cursor, bytes.size - cursor)
        val expectedSha = digest.digest().hex()
        changes.forEach { buffer.putInt(it.offset, it.replacement) }
        val actualSha = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        if (actualSha != expectedSha) {
            changes.forEach { buffer.putInt(it.offset, it.expected) }
            check(MessageDigest.getInstance("SHA-256").digest(bytes).hex() == baseSha) {
                "Popup fallback verification failed"
            }
            return Result(baseSha, emptySet(), requestedKeys)
        }
        return Result(expectedSha, accepted.mapTo(linkedSetOf()) { it.rule.key }, rejectedKeys)
    }

    private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 0xff) }
}
