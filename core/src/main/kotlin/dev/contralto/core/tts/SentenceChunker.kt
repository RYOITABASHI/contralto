package dev.contralto.core.tts

/**
 * Splits a reply into the pieces sent to the remote TTS server one request each (docs/tts-server.md). The first
 * piece is the first sentence alone, so the first audio comes back as early as possible; the rest are merged up to
 * [maxChars] so a long reply is a handful of requests, not one per clause. A sentence longer than [maxChars] is cut at
 * the last comma / space before the limit (else hard at the limit). Character scanning only, no regex (Android ICU).
 *
 * Sentence ends: 。．！？!?… and a newline; "." only before whitespace or the end ("3.5" and "example.com" stay whole).
 */
object SentenceChunker {
    const val MAX_CHARS = 120
    /** A first sentence shorter than this ("はい。", "OK.") is merged with the next one. */
    const val MIN_FIRST = 6

    private const val ENDS = "。．！？!?…\n"
    private const val SOFT = "、，,;；：:　 "

    fun chunks(text: String, maxChars: Int = MAX_CHARS): List<String> {
        val sentences = sentences(text).flatMap { hardSplit(it, maxChars) }
        if (sentences.isEmpty()) return emptyList()
        val out = ArrayList<String>()
        var first = sentences[0]
        var i = 1
        while (first.length < MIN_FIRST && i < sentences.size && first.length + sentences[i].length <= maxChars) {
            first = join(first, sentences[i]); i++
        }
        out += first
        var cur = ""
        while (i < sentences.size) {
            val s = sentences[i++]
            cur = when {
                cur.isEmpty() -> s
                cur.length + s.length + 1 <= maxChars -> join(cur, s)
                else -> { out += cur; s }
            }
        }
        if (cur.isNotEmpty()) out += cur
        return out
    }

    /** The sentences of [text], trimmed, each keeping its end mark. */
    fun sentences(text: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var k = 0
        while (k < text.length) {
            val c = text[k]
            sb.append(c)
            val end = c in ENDS || (c == '.' && (k + 1 == text.length || text[k + 1].isWhitespace()))
            if (end) {
                // Keep runs of end marks / closing brackets with their sentence ("本当？！", "Done!)").
                while (k + 1 < text.length && (text[k + 1] in ENDS || text[k + 1] in CLOSERS) && text[k + 1] != '\n') {
                    k++; sb.append(text[k])
                }
                flush(sb, out)
            }
            k++
        }
        flush(sb, out)
        return out
    }

    private const val CLOSERS = "」』）)】\"'”’"

    private fun flush(sb: StringBuilder, out: MutableList<String>) {
        val s = sb.toString().trim()
        if (s.isNotEmpty() && s.any { it.isLetterOrDigit() }) out += s
        else if (s.isNotEmpty() && out.isNotEmpty()) out[out.size - 1] = out.last() + s
        sb.setLength(0)
    }

    private fun hardSplit(s: String, maxChars: Int): List<String> {
        if (s.length <= maxChars) return listOf(s)
        val out = ArrayList<String>()
        var rest = s
        while (rest.length > maxChars) {
            var cut = -1
            for (j in maxChars - 1 downTo maxChars / 2) if (rest[j] in SOFT) { cut = j + 1; break }
            if (cut < 0) cut = if (Character.isHighSurrogate(rest[maxChars - 1])) maxChars - 1 else maxChars
            out += rest.substring(0, cut).trim()
            rest = rest.substring(cut).trim()
        }
        if (rest.isNotEmpty()) out += rest
        return out.filter { it.isNotEmpty() }
    }

    /** Chunks back into one text (the system voice's fallback for the rest of a reply). */
    fun joinAll(parts: List<String>): String = parts.fold("") { acc, p -> if (acc.isEmpty()) p else join(acc, p) }

    /** Latin text needs a space between sentences; CJK does not. */
    private fun join(a: String, b: String): String =
        if (a.last().code < 0x3000 && b.first().code < 0x3000) "$a $b" else a + b
}
