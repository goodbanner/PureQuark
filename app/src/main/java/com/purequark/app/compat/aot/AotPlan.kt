package com.purequark.app.compat.aot

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** A discovered manifest. Guards are original words; only declared changes are written. */
internal data class AotPlan(val asset: String, val groups: List<Group>, val rejected: Set<String>) {
    data class Word(val offset: Int, val expected: Int, val replacement: Int = expected)
    data class Group(val key: String, val words: List<Word>, val dependency: String = "") {
        fun valid(bytes: ByteArray): Boolean {
            val b = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            return words.isNotEmpty() && words.any { it.expected != it.replacement } &&
                    words.map { it.offset }.distinct().size == words.size && words.all {
                it.offset >= 0 && it.offset % 4 == 0 && it.offset <= bytes.size - 4 && b.getInt(it.offset) == it.expected
            }
        }
    }
    data class Applied(val sha: String, val applied: Set<String>, val rejected: Set<String>)
    fun apply(bytes: ByteArray, requested: Set<String>): Applied {
        check(groups.map { it.key }.distinct().size == groups.size)
        val accepted = linkedMapOf<String, Group>()
        val failures = rejected.intersect(requested).toMutableSet()
        for (group in groups.filter { it.key in requested }) {
            if (group.valid(bytes)) accepted[group.key] = group else failures += group.key
        }
        do {
            val invalid = accepted.values.filter { it.dependency.isNotEmpty() && it.dependency !in accepted }
            invalid.forEach { accepted.remove(it.key); failures += it.key }
        } while (invalid.isNotEmpty())
        val collisions = accepted.values.flatMap { g -> g.words.filter { it.expected != it.replacement }.map { it.offset to g.key } }
            .groupBy({ it.first }, { it.second }).values.filter { it.size > 1 }.flatten().toSet()
        collisions.forEach { accepted.remove(it); failures += it }
        // A dependency can itself have been rejected for a collision.
        accepted.values.filter { it.dependency.isNotEmpty() && it.dependency !in accepted }.map { it.key }
            .forEach { accepted.remove(it); failures += it }
        failures += requested - accepted.keys
        val changes = accepted.values.flatMap { it.words }.filter { it.expected != it.replacement }.sortedBy { it.offset }
        val digest = MessageDigest.getInstance("SHA-256")
        val word = ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN)
        var cursor = 0
        for (change in changes) {
            digest.update(bytes, cursor, change.offset - cursor)
            word.putInt(0, change.replacement); digest.update(word.array())
            cursor = change.offset + 4
        }
        digest.update(bytes, cursor, bytes.size - cursor)
        val predicted = digest.digest().hex()
        val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        changes.forEach { buffer.putInt(it.offset, it.replacement) }
        if (sha(bytes) != predicted) {
            changes.forEach { buffer.putInt(it.offset, it.expected) }
            error("AOT write digest mismatch; original bytes restored")
        }
        return Applied(predicted, accepted.keys.toSet(), failures)
    }
    fun encode(fingerprint: String): ByteArray = ByteArrayOutputStream().use { output ->
        DataOutputStream(output).use { out ->
            out.writeUTF(REVISION); out.writeUTF(fingerprint); out.writeUTF(asset)
            out.writeInt(groups.size)
            for (group in groups) {
                out.writeUTF(group.key); out.writeUTF(group.dependency); out.writeInt(group.words.size)
                for (word in group.words) { out.writeInt(word.offset); out.writeInt(word.expected); out.writeInt(word.replacement) }
            }
            out.writeInt(rejected.size); rejected.sorted().forEach(out::writeUTF)
        }
        output.toByteArray()
    }
    companion object {
        const val REVISION = "dart-locator-11"
        const val PERSONAL = "entry.personal"
        const val HOME = "entry.drive_home"
        const val FILE = "entry.drive_file"
        const val TRANSPORT = "entry.drive_transport"
        val entries = setOf(PERSONAL, HOME, FILE, TRANSPORT)
        fun decode(bytes: ByteArray, fingerprint: String, allowed: Set<String>): AotPlan {
            check(bytes.size <= 512 * 1024)
            DataInputStream(ByteArrayInputStream(bytes)).use { input ->
                check(input.readUTF() == REVISION && input.readUTF() == fingerprint)
                val asset = input.readUTF()
                val groups = List(input.readInt().also { check(it in 0..allowed.size) }) {
                    val key = input.readUTF(); val dependency = input.readUTF()
                    check(key in allowed && (dependency.isEmpty() || dependency in entries))
                    val words = List(input.readInt().also { check(it in 1..10000) }) {
                        Word(input.readInt(), input.readInt(), input.readInt())
                    }
                    Group(key, words, dependency)
                }
                val rejected = List(input.readInt().also { check(it in 0..allowed.size) }) { input.readUTF().also { check(it in allowed) } }.toSet()
                check(input.read() == -1 && groups.map { it.key }.distinct().size == groups.size)
                check(groups.map { it.key }.toSet().intersect(rejected).isEmpty())
                check(groups.map { it.key }.toSet() + rejected == allowed)
                return AotPlan(asset, groups, rejected)
            }
        }
        fun sha(bytes: ByteArray): String = MessageDigest.getInstance("SHA-256").digest(bytes).hex()
        private fun ByteArray.hex(): String = joinToString("") { "%02x".format(it.toInt() and 255) }
    }
}

internal object Arm64 {
    const val NOP = 0xd503201f.toInt()
    const val FALSE = 0x9100c2c0.toInt()
    data class Memory(val load: Boolean, val base: Int, val items: List<Pair<Int, Int>>)
    fun memory(w: Int): Memory? {
        val op = w and 0xffc00000.toInt()
        val unscaled = w and 0xffe00c00.toInt()
        val rn = w ushr 5 and 31; val rt = w and 31
        if (op == 0xf9000000.toInt() || op == 0xf9400000.toInt())
            return Memory(op == 0xf9400000.toInt(), rn, listOf(rt to ((w ushr 10 and 4095) * 8)))
        if (unscaled == 0xf8000000.toInt() || unscaled == 0xf8400000.toInt())
            return Memory(unscaled == 0xf8400000.toInt(), rn, listOf(rt to ((w shl 11) shr 23)))
        if (op == 0xa9000000.toInt() || op == 0xa9400000.toInt()) {
            val offset = ((w shl 10) shr 25) * 8
            return Memory(op == 0xa9400000.toInt(), rn, listOf(rt to offset, (w ushr 10 and 31) to offset + 8))
        }
        return null
    }
    fun branch(from: Int, to: Int, link: Boolean = false): Int {
        val delta = to.toLong() - from
        check(delta % 4 == 0L && delta / 4 in -33554432L..33554431L)
        return (if (link) 0x94000000.toInt() else 0x14000000) or ((delta / 4).toInt() and 0x3ffffff)
    }
    fun conditional(from: Int, to: Int, condition: Int): Int {
        val delta = to.toLong() - from
        check(delta % 4 == 0L && delta / 4 in -262144L..262143L && condition in 0..15)
        return 0x54000000 or (((delta / 4).toInt() and 0x7ffff) shl 5) or condition
    }
    fun pool(index: Int, register: Int, base: Int = 8, compressed: Boolean = false): IntArray {
        val offset = Math.addExact(16, Math.multiplyExact(index, 8))
        val high = offset / 4096; val low = offset % 4096; val scale = if (compressed) 4 else 8
        check(high in 0..4095 && low % scale == 0)
        return intArrayOf(0x91400360.toInt() or (high shl 10) or base,
            (if (compressed) 0xb9400000.toInt() else 0xf9400000.toInt()) or ((low / scale) shl 10) or (base shl 5) or register)
    }
    fun ldurW(register: Int, base: Int, offset: Int): Int {
        check(offset in -256..255)
        return 0xb8400000.toInt() or ((offset and 511) shl 12) or (base shl 5) or register
    }
}
