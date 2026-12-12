package com.purequark.app.compat.aot

import java.math.BigInteger
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Verified Dart serializer family, independent of Quark version and code offsets.
 * Unsupported serializers, deferred code and ELF mappings fail before any write.
 * Primitive reference tables avoid allocating a Kotlin object for each heap object.
 */
internal class DartSnapshot(val bytes: ByteArray) {
    data class Function(val ref: Int, val name: String, val owner: String, val source: String, val entry: Int, val kind: Int)
    data class Load(val pc: Int, val index: Int, val register: Int, val ref: Int)
    data class Call(val pc: Int, val target: Int)
    private class Cluster(
        val cid: Int, var count: Int, val begin: Int, val tags: Int,
        var lengths: IntArray = intArrayOf(), var offsets: IntArray = intArrayOf(), var nextField: Int = -1,
    )
    private class Ints {
        private var values = IntArray(1 shl 18)
        var size = 0
            private set
        fun add(value: Int) {
            check(size < 16_000_000) { "Snapshot reference budget exceeded" }
            if (size == values.size) values = values.copyOf(values.size * 2)
            values[size++] = value
        }
        operator fun get(index: Int): Int = values[index]
    }
    private val buffer = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
    private val symbols = symbols()
    private val data = checkNotNull(symbols["_kDartIsolateSnapshotData"]).first
    val textStart = checkNotNull(symbols["_kDartIsolateSnapshotInstructions"]).first
    val textEnd = textStart + checkNotNull(symbols["_kDartIsolateSnapshotInstructions"]).second
    private val cid: IntArray
    private val first: IntArray
    private val counts: IntArray
    private val refs = Ints()
    private val texts: Array<String?>
    private val numbers: LongArray
    private val code: IntArray
    private val functionRefs: IntArray
    private val starts: IntArray
    val pool: IntArray
    private val functionsByOwner = HashMap<String, List<Function>>()
    private val ownerNames = HashMap<Int, String>()

    init {
        check(word(data) == 0xdcdcf5f5.toInt()) { "Not a Dart snapshot" }
        check(ascii(data + 20, 32) == "8e9e7b5e2797bef96005c8bee0d1181e") { "Unsupported Dart serializer" }
        val featuresEnd = zero(data + 52)
        val features = ascii(data + 52, featuresEnd - data - 52).split(' ').toSet()
        check(listOf("product", "llvm_compiler", "arm64", "android", "compressed-pointers", "no-shared_data", "no-code_comments")
            .all { it in features }) { "Unsupported Dart ABI/features" }
        val image = checked(data.toLong() + ((long(data + 4) + 67) / 64) * 64)
        val reader = Reader(featuresEnd + 1, image)
        val base = reader.u()
        val total = reader.u()
        val clusterCount = reader.u()
        val instructionCount = reader.u()
        val tableOffset = reader.u()
        check(base in 1..total && total <= 2_000_000 && clusterCount in 1..10_000 && instructionCount in 1..600_000)
        cid = IntArray(total + 1); first = IntArray(total + 1); counts = IntArray(total + 1)
        texts = arrayOfNulls(total + 1); numbers = LongArray(total + 1); code = IntArray(total + 1)
        reader.total = total
        val clusters = ArrayList<Cluster>(clusterCount)
        var next = base + 1
        fun canonical(c: Cluster) {
            if (c.tags and 2 == 0) return
            reader.u()
            val start = reader.u()
            check(start <= c.count)
            repeat(c.count - start) { reader.u() }
        }
        repeat(clusterCount) {
            val tags = reader.s()
            val c = Cluster(tags ushr 12, reader.u(), next, tags)
            check(c.count <= total)
            when {
                c.cid in setOf(93,94,95,24,25,26) -> {
                    var offset = 0L
                    c.offsets = IntArray(c.count) { offset += reader.u().toLong() * 16; checked(offset) }
                    if (c.cid == 93) canonical(c)
                }
                c.cid == 5 -> { repeat(c.count) { reader.s() }; c.count += reader.u() }
                c.cid == 18 -> {
                    repeat(c.count) { reader.s() }
                    check(reader.u() == 0) { "Deferred Dart code is unsupported" }
                }
                c.cid in setOf(17,23,28,29,30,47,67,90,91) || c.cid in 112..167 && (c.cid - 112) % 4 == 0 -> {
                    c.lengths = IntArray(c.count) { reader.u().also { check(it <= total) } }
                    if (c.cid == 47) canonical(c)
                }
                c.cid in 49..52 -> canonical(c)
                c.cid == 61 -> repeat(c.count) {
                    val value = reader.big(192)
                    check(value.bitLength() <= 63) { "Dart integer exceeds signed 64-bit range" }
                    numbers[next + it] = value.toLong()
                }
                c.cid >= 175 || c.cid == 45 || c.cid in 96..111 -> {
                    c.nextField = reader.s()
                    val size = reader.s()
                    check(c.nextField in 2..size && size < 10000)
                }
                else -> check(c.cid in setOf(6,7,8,9,10,11,12,13,14,15,35,36,37,38,39,42,43,46,57,62,64,65,66,77,79,80,87,89,92) ||
                        c.cid in 112..169) { "Unsupported allocation CID ${c.cid}" }
            }
            check(c.count <= total - next + 1)
            next += c.count; clusters += c
        }
        check(next == total + 1)
        val table = checked(image.toLong() + tableOffset + 16)
        check(word(table + 4) == instructionCount && word(table + 8) == 0)
        val entries = IntArray(instructionCount) { i ->
            checked(textStart.toLong() + word(table + 16 + i * 8)).also { check(it in textStart until textEnd && it % 4 == 0) }
        }
        starts = entries.distinct().sorted().toIntArray()
        var readPool: IntArray? = null
        val functions = ArrayList<Int>(220_000)
        for (c in clusters) {
            val bitmap = if (c.nextField >= 0) reader.big() else BigInteger.ZERO
            for (id in c.begin until c.begin + c.count) {
                cid[id] = c.cid
                first[id] = refs.size
                fun take(n: Int) { check(n in 0..total); repeat(n) { refs.add(reader.ref()) } }
                fun length(): Int = reader.u().also { check(it == c.lengths[id - c.begin]) }
                when {
                    c.cid in 93..95 -> {
                        val at = checked(image.toLong() + c.offsets[id - c.begin])
                        val actual = word(at) ushr 12
                        val n = word(at + 8) / 2
                        check(actual in 94..95 && n in 0..1_000_000)
                        val size = n * if (actual == 94) 1 else 2
                        bounds(at + 16, size)
                        texts[id] = String(bytes, at + 16, size, if (actual == 94) Charsets.ISO_8859_1 else Charsets.UTF_16LE)
                        cid[id] = actual
                    }
                    c.cid == 61 || c.cid in 24..26 -> Unit
                    c.cid == 62 -> numbers[id] = reader.big(192).toLong()
                    c.nextField >= 0 -> repeat(c.nextField - 2) { field ->
                        if (bitmap.testBit(field + 2)) { reader.skip(); reader.skip(); refs.add(0) }
                        else refs.add(reader.ref())
                    }
                    c.cid == 52 -> { take(3); reader.s(); reader.s(); reader.byte() }
                    c.cid == 49 -> { take(3); reader.u() }
                    c.cid == 47 -> { val n = length(); reader.s(); reader.u(); take(n + 1) }
                    c.cid == 18 -> { reader.u(); take(6); code[id] = entries[id - c.begin] }
                    c.cid == 7 -> {
                        take(4)
                        val index = reader.u(); check(index in 0..entries.size)
                        code[id] = if (index == 0) 0 else entries[index - 1]
                        numbers[id] = reader.s().toLong(); functions += id
                    }
                    c.cid == 57 -> take(6)
                    c.cid == 50 -> { take(6); reader.byte(); reader.s(); reader.s() }
                    c.cid == 51 -> { take(4); reader.byte() }
                    c.cid == 67 -> { check(reader.u() and 65535 == c.lengths[id - c.begin]); take(c.lengths[id - c.begin]) }
                    c.cid == 87 || c.cid == 89 -> take(5)
                    c.cid == 90 || c.cid == 91 || c.cid == 17 -> { val n = length(); if (c.cid != 17) reader.ref(); take(n) }
                    c.cid == 5 -> {
                        take(13); val classId = reader.s(); numbers[id] = classId.toLong()
                        repeat(6) { reader.s() }
                        if (classId < 1048576) reader.skip()
                    }
                    c.cid == 6 -> take(2)
                    c.cid == 8 -> take(4)
                    c.cid == 9 -> { take(2); reader.u() }
                    c.cid == 11 -> { take(4); reader.s(); code[id] = reader.ref() }
                    c.cid == 12 -> { take(1); reader.s() }
                    c.cid == 13 -> { take(10); reader.s(); reader.s(); reader.byte(); reader.byte() }
                    c.cid == 23 -> {
                        val n = length(); check(readPool == null)
                        readPool = IntArray(n) {
                            val bits = reader.byte()
                            if (bits ushr 5 != 0) 0 else when (bits and 15) {
                                1 -> reader.ref()
                                0 -> { reader.skip(); 0 }
                                else -> { check(bits and 15 == 2); 0 }
                            }
                        }
                    }
                    c.cid == 28 -> {
                        val n = reader.u() ushr 1; check(n == c.lengths[id - c.begin]); take(1)
                        repeat(n) { reader.s(); reader.s(); reader.advance(3) }
                    }
                    c.cid == 35 -> { take(2); reader.byte() }
                    c.cid == 38 -> { take(1); reader.s(); reader.s() }
                    c.cid == 39 -> { take(1); reader.s() }
                    c.cid == 92 -> take(3)
                    c.cid == 112 || c.cid == 136 -> {
                        val n = length(); reader.advance(Math.multiplyExact(n, if (c.cid == 112) 1 else 8))
                    }
                    else -> error("Unsupported serializer CID ${c.cid}")
                }
                counts[id] = refs.size - first[id]
            }
        }
        check(reader.position < image)
        pool = checkNotNull(readPool)
        functionRefs = functions.toIntArray()
        for (id in functionRefs) check(string(ref(id, 0)) != null || ref(id, 0) <= base)
    }

    fun ref(id: Int, index: Int): Int = if (id in first.indices && index in 0 until counts[id]) refs[first[id] + index] else 0
    fun string(id: Int): String? = texts.getOrNull(id)
    fun kind(id: Int): Int = cid.getOrElse(id) { 0 }
    fun number(id: Int): Long { check(kind(id) == 61); return numbers[id] }
    fun double(id: Int): Double { check(kind(id) == 62); return java.lang.Double.longBitsToDouble(numbers[id]) }
    fun values(id: Int): List<String> {
        check(kind(id) in 90..91)
        return (0 until counts[id]).map { i -> val r = ref(id, i); string(r) ?: if (kind(r) == 61) number(r).toString() else "#$r" }
    }
    fun hasStringReference(id: Int, value: String): Boolean =
        (0 until counts.getOrElse(id) { 0 }).any { string(ref(id, it)) == value }
    fun function(id: Int): Function {
        check(kind(id) == 7)
        val owner = ref(id, 1)
        val script = if (kind(owner) == 6) ref(owner, 1) else ref(owner, 6)
        return Function(id, clean(string(ref(id, 0)).orEmpty()), ownerName(ref(id,1)),
            string(ref(script, 0)).orEmpty(), code[id], (numbers[id] and 31).toInt())
    }
    private fun ownerName(owner: Int): String = ownerNames.getOrPut(owner) {
        val type = if (kind(owner) == 6) ref(owner,0) else owner
        clean(string(ref(type,0)).orEmpty())
    }
    fun owned(owner: String): List<Function> = functionsByOwner.getOrPut(owner) {
        functionRefs.asSequence().filter { code[it] != 0 && ownerName(ref(it,1)) == owner }.map(::function).toList()
    }
    fun find(owner: String, name: String, kind: Int = 0, source: String? = null): Function =
        owned(owner).singleOrNull { it.name == name && it.kind == kind && (source == null || it.source == source) }
            ?: error("Ambiguous/missing Dart function $owner.$name")
    fun matching(predicate: (Function) -> Boolean): List<Function> =
        functionRefs.asSequence().filter { code[it] != 0 }.map(::function).filter(predicate).distinctBy { it.entry }.toList()
    fun end(entry: Int): Int {
        val index = starts.binarySearch(entry); check(index >= 0 && index + 1 < starts.size)
        return starts[index + 1].also { check(it > entry && it - entry < 2_000_000) }
    }
    fun calls(f: Function): List<Call> = (f.entry until end(f.entry) step 4).mapNotNull { pc ->
        if (word(pc) ushr 26 == 0x25) Call(pc, branch(pc)) else null
    }
    fun call(from: Function, to: Function): Call = calls(from).single { it.target == to.entry }
    fun branch(pc: Int): Int {
        val w = word(pc); check(w ushr 26 in setOf(5,0x25)); return pc + ((w shl 6) shr 6) * 4
    }
    fun conditional(pc: Int, condition: Int): Int {
        val w = word(pc); expect(pc, 0x54000000 or condition, 0xff00001f.toInt())
        return pc + (((w ushr 5 and 0x7ffff) shl 13) shr 13) * 4
    }
    fun poolIndex(value: String): Int = pool.indices.single { string(pool[it]) == value }
    fun field(owner: String, name: String): Int {
        val ids = cid.indices.filter { cid[it] == 11 && clean(string(ref(it, 0)).orEmpty()) == name &&
                clean(string(ref(ref(it, 1), 0)).orEmpty()) == owner }
        return Math.toIntExact(number(code[ids.single()]) * 4 - 1)
    }
    fun classId(name: String): Int = Math.toIntExact(numbers[cid.indices.single {
        cid[it] == 5 && clean(string(ref(it,0)).orEmpty()) == name
    }])
    fun loads(f: Function): List<Load> {
        val bases = IntArray(32) { -1 }; bases[27] = 0
        val constants = LongArray(32) { -1 }
        val result = ArrayList<Load>()
        for (pc in f.entry until end(f.entry) step 4) {
            val w = word(pc); val rd = w and 31; val rn = w ushr 5 and 31
            if (w ushr 26 == 0x25) { for (n in 0..26) { bases[n] = -1; constants[n] = -1 }; continue }
            if (w and 0x7f000000 == 0x11000000) {
                val imm = (w ushr 10 and 4095) * if (w and (1 shl 22) != 0) 4096 else 1
                bases[rd] = if (bases[rn] >= 0) bases[rn] + imm else -1
                constants[rd] = if (constants[rn] >= 0) constants[rn] + imm else -1
                continue
            }
            if (w and 0x7f800000 == 0x52800000) {
                constants[rd] = (w ushr 5 and 65535).toLong() shl ((w ushr 21 and 3) * 16); bases[rd] = -1; continue
            }
            var offset = -1
            if (w and 0x3b000000 == 0x39000000 && w and (1 shl 22) != 0) {
                if (bases[rn] >= 0) offset = bases[rn] + ((w ushr 10 and 4095) shl (w ushr 30))
                bases[rd] = -1; constants[rd] = -1
            } else if (w and 0xffe00c00.toInt() == 0xf8606800.toInt()) {
                val value = constants[w ushr 16 and 31]
                if (bases[rn] >= 0 && value in 0..Int.MAX_VALUE.toLong()) offset = bases[rn] + value.toInt()
                bases[rd] = -1; constants[rd] = -1
            } else if (rd != 27 && (w and 0x1f000000 == 0x10000000 || w and 0x3b200000 == 0x38000000)) {
                bases[rd] = -1; constants[rd] = -1
            }
            val index = (offset - 16) / 8
            if (offset >= 16 && (offset - 16) % 8 == 0 && index in pool.indices) result += Load(pc, index, rd, pool[index])
        }
        return result
    }
    fun word(at: Int): Int { bounds(at,4); return buffer.getInt(at) }
    fun expect(at: Int, expected: Int, mask: Int = -1) { check(word(at) and mask == expected) { "AOT instruction mismatch at ${at.toString(16)}" } }
    private fun long(at: Int): Long { bounds(at,8); return buffer.getLong(at) }
    private fun checked(value: Long): Int = Math.toIntExact(value).also { check(it >= 0) }
    private fun bounds(at: Int, count: Int) { check(at >= 0 && count >= 0 && at <= bytes.size - count) }
    private fun ascii(at: Int, size: Int): String { bounds(at,size); return String(bytes,at,size,Charsets.US_ASCII) }
    private fun zero(at: Int): Int { bounds(at,1); var p = at; while (p < bytes.size && bytes[p] != 0.toByte()) p++; check(p < bytes.size); return p }
    private fun symbols(): Map<String, Pair<Int, Int>> {
        check(word(0) == 0x464c457f && bytes[4] == 2.toByte() && bytes[5] == 1.toByte() && buffer.getShort(18).toInt() == 183)
        val sectionOffset = checked(long(40)); val size = buffer.getShort(58).toInt() and 65535
        val count = buffer.getShort(60).toInt() and 65535
        check(size >= 64 && count in 1..4096); bounds(sectionOffset,Math.multiplyExact(size,count))
        val result = HashMap<String, Pair<Int, Int>>()
        for (i in 0 until count) {
            val at = sectionOffset + i * size
            if (word(at + 4) !in setOf(2,11)) continue
            val offset = checked(long(at+24)); val length = checked(long(at+32)); val stride = checked(long(at+56))
            check(stride >= 24 && length % stride == 0)
            val link = word(at+40); check(link in 0 until count)
            val strings = checked(long(sectionOffset + link * size + 24)); bounds(offset,length)
            for (p in offset until offset + length step stride) {
                val n = Math.addExact(strings,word(p)); val end = zero(n); val name = ascii(n,end-n)
                if (!name.startsWith("_kDart")) continue
                val va = checked(long(p+8)); val nBytes = checked(long(p+16))
                val section = buffer.getShort(p+6).toInt() and 65535; check(section in 1 until count)
                val sh = sectionOffset + section * size
                check(long(sh+16) == long(sh+24)) { "Unsupported AOT ELF mapping" }
                bounds(va,nBytes); result[name] = va to nBytes
            }
        }
        return result
    }
    private inner class Reader(var position: Int, private val limit: Int) {
        var total = Int.MAX_VALUE
        fun byte(): Int { check(position < limit); return bytes[position++].toInt() and 255 }
        fun advance(n: Int) { check(n >= 0 && position <= limit-n); position += n }
        private fun variable(marker: Int): Int {
            var value = 0L; var multiplier = 1L
            repeat(8) {
                val b = byte()
                if (b >= 128) return Math.toIntExact(value + (b-marker)*multiplier)
                value += b*multiplier; multiplier *= 128
            }
            error("Oversized Dart integer")
        }
        fun u(): Int = variable(128).also { check(it >= 0) }
        fun s(): Int = variable(192)
        fun big(marker: Int = 128): BigInteger {
            var result = BigInteger.ZERO
            repeat(10) { i ->
                val b = byte()
                result = result.add(BigInteger.valueOf((if (b >= 128) b-marker else b).toLong()).shiftLeft(i*7))
                if (b >= 128) return result
            }
            error("Oversized Dart word")
        }
        fun skip() { repeat(10) { if (byte() >= 128) return }; error("Oversized Dart word") }
        fun ref(): Int {
            var value = 0L
            repeat(5) {
                val b = byte(); value = value*128 + (b and 127)
                if (b >= 128) return Math.toIntExact(value).also { check(it in 1..total) }
            }
            error("Oversized Dart reference")
        }
    }
    companion object {
        private val privateSuffix = Regex("@\\d+")
        fun clean(name: String): String = name.replace(privateSuffix,"")
    }
}
