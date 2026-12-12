package com.purequark.app.feature.video.subtitle.runtime

import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.CodingErrorAction

/** In-memory, bounded timeline. Payloads are never logged or written to disk. */
internal class SubtitleLiveBuffer {
    private data class Cue(val start: Long, val end: Long, val text: String)
    private val cues = ArrayList<Cue>()
    private val clears = ArrayList<Long>()
    private var bytes = 0
    var received = 0
        private set
    var late = 0
        private set
    var epoch = 0L
        private set

    fun reset(epoch: Long) {
        cues.clear(); clears.clear(); bytes = 0
        this.epoch = epoch
    }

    fun accept(payload: ByteArray, positionUs: Long, expectedEpoch: Long = epoch): Int {
        require(payload.size in 20..600_000)
        val input = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN)
        require(input.int == 2)
        val state = input.int
        val incomingEpoch = input.long
        // Reject bytes drained before a concurrent native seek invalidated them.
        if (incomingEpoch != expectedEpoch) return -1
        if (epoch != expectedEpoch) reset(expectedEpoch)
        val count = input.int
        require(count in 0..128 && (state == 0 || state == 11 || count == 0))
        prune(positionUs)
        repeat(count) {
            require(input.remaining() >= 20)
            val start = input.long
            val end = input.long
            val length = input.int
            require(start in 0..604_800_000_000L && length in 0..65536 && length <= input.remaining())
            val raw = ByteArray(length)
            input.get(raw)
            received++
            if (length == 0) {
                require(end == start)
                if (start !in clears) clears += start
            } else {
                require(end in (start + 1)..609_094_967_295L)
                val text = plain(Charsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(raw)).toString())
                if (end <= positionUs) late++
                else if (text.isNotBlank() && cues.none { it.start == start && it.end == end && it.text == text }) {
                    require(cues.size < 256 && bytes + text.length <= 262144)
                    cues += Cue(start, end, text)
                    bytes += text.length
                }
            }
        }
        require(!input.hasRemaining())
        require(clears.size <= 256)
        return state
    }
    fun at(positionUs: Long): String {
        val clear = clears.filter { it <= positionUs }.maxOrNull() ?: Long.MIN_VALUE
        return cues.asSequence().filter { it.start <= positionUs && positionUs < it.end && it.start >= clear }
            .sortedBy { it.start }.map { it.text }.distinct().joinToString("\n")
    }
    private fun prune(positionUs: Long) {
        cues.removeAll { if (it.end <= positionUs) { bytes -= it.text.length; true } else false }
        val last = clears.filter { it <= positionUs }.maxOrNull()
        clears.removeAll { it < positionUs && it != last }
    }
    companion object {
        private val drawingTag = Regex("""\\p(\d+)""")
        // Decoder outputs ASS events; use the host's configured appearance,
        // not media-provided drawing/position overrides for this text preview.
        fun plain(text: String): String {
            val result = StringBuilder()
            var offset = 0
            var drawing = false
            while (offset < text.length) {
                val char = text[offset]
                if (char == '{' && text.getOrNull(offset + 1) == '\\') {
                    val end = text.indexOf('}', offset + 2)
                    if (end < 0) { offset++; continue }
                    val tag = text.substring(offset, end + 1)
                    drawingTag.findAll(tag).forEach { drawing = it.groupValues[1] != "0" }
                    offset = end + 1
                } else if (char == '\\' && offset + 1 < text.length) {
                    val next = text[offset + 1]
                    if (!drawing) result.append(when (next) { 'N', 'n' -> '\n'; 'h' -> ' '; else -> next })
                    offset += 2
                } else {
                    if (!drawing && (char >= ' ' || char == '\n' || char == '\t')) result.append(char)
                    offset++
                }
            }
            return result.toString().trim()
        }
    }
}
