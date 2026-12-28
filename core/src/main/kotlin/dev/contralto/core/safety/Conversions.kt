package dev.contralto.core.safety

import dev.contralto.core.rules.CommandText
import kotlin.math.abs

/**
 * "2:15:00" on the screen and "135 minutes" in the answer: worked out again here, not believed. One time or one distance in another
 * unit, nothing else: no sums, shares or prices. "2:15" is left out, as it may be a time of day or minutes and seconds.
 */
internal object Conversions {
    enum class Kind { TIME, DISTANCE }
    /** [value] in seconds or metres; [step]: what the last digit stands for; [numbers]: as [ClaimCheck.numbers] reads them. */
    data class Quantity(val kind: Kind, val value: Double, val step: Double, val numbers: List<String>)

    private class U(val kind: Kind, val size: Double)
    private const val NUM = "(\\d+(?:,\\d{3})*(?:\\.\\d+)?)"
    private const val HOURS = "hours?|hrs?|h|時間|小时"
    private const val MINUTES = "minutes?|mins?|分(?:钟|間)?"
    private const val SECONDS = "seconds?|secs?|s|秒(?:钟|間)?"
    private const val KM = "kilomet(?:er|re)s?|km|キロメートル|キロ(?!グラム|カロリー|バイト|ワット)|公里"
    private const val MILES = "miles?|mi|マイル|英里"
    private const val METRES = "met(?:er|re)s?|m|メートル|米(?!ドル|国)"
    private val I = RegexOption.IGNORE_CASE
    private val CLOCK = Regex("(?<![\\d:.])(\\d{1,3}):([0-5]\\d):([0-5]\\d)(?![\\d:])")
    /** 「3時5分」 is a time of day, "50 km/h" a speed, "20 m2" an area. */
    private val AMOUNT = Regex("(?<![\\d.,:時点-])$NUM\\s*(?:($HOURS)|($MINUTES)|($SECONDS)|(?:($KM)|($MILES)|($METRES))(?![23]))(?![a-z/])", I)
    private val UNITS = listOf(U(Kind.TIME, 3600.0), U(Kind.TIME, 60.0), U(Kind.TIME, 1.0), U(Kind.DISTANCE, 1000.0), U(Kind.DISTANCE, 1609.344), U(Kind.DISTANCE, 1.0))
    private val JOIN = Regex("\\s*(?:and|と|,)?\\s*", I)
    private val LONE = Regex("$NUM[.。]?")
    /** The unit the owner wants when the answer is a bare number: "in minutes", 「何分」. */
    private val ASKED = Regex("(?:\\b(?:in|how many)\\s+|何|多少)(?:(hours?|時間|小时)|(minutes?|分)|(seconds?|秒)|(kilomet(?:er|re)s?|km|キロ|公里)|(miles?|マイル|英里)|(met(?:er|re)s?|メートル|米))(?![a-z])", I)

    private fun number(s: String) = s.replace(",", "").toDouble()
    private fun step(s: String): Double = s.substringAfter('.', "").fold(1.0) { x, _ -> x / 10 }

    fun quantities(s: String): List<Quantity> {
        val t = CommandText.nfkc(s)
        val out = CLOCK.findAll(t).mapTo(ArrayList()) { m ->
            val (h, min, sec) = m.destructured
            Quantity(Kind.TIME, h.toInt() * 3600.0 + min.toInt() * 60 + sec.toInt(), 1.0, ClaimCheck.numbers(m.value))
        }
        var open: Quantity? = null
        var end = 0
        for (m in AMOUNT.findAll(t)) {
            var i = (2..7).first { m.groups[it] != null } - 2
            val before = open?.takeIf { it.kind == Kind.TIME && it.step > 1 && JOIN.matches(t.substring(end, m.range.first)) }
            if (before != null && before.step == 3600.0 && m.groupValues[7].equals("m", true)) i = 1 // 2h 15m
            val u = UNITS[i]
            val q = Quantity(u.kind, number(m.groupValues[1]) * u.size, step(m.groupValues[1]) * u.size, ClaimCheck.numbers(m.groupValues[1]))
            open = if (before != null && u.kind == Kind.TIME && u.size < before.step) {
                out.removeAt(out.lastIndex)
                Quantity(q.kind, before.value + q.value, q.step, before.numbers + q.numbers)
            } else q
            out += open
            end = m.range.last + 1
        }
        return out
    }

    /** The numbers of [text] that are one of [sources] in another unit, rounded at its last digit. */
    fun proven(text: String, sources: List<Quantity>, ownerWords: String): Set<String> {
        if (sources.isEmpty()) return emptySet()
        val t = CommandText.nfkc(text).trim()
        val said = LONE.matchEntire(t)?.groupValues?.get(1)?.let { n ->
            val u = ASKED.findAll(CommandText.nfkc(ownerWords)).map { m -> (1..6).first { m.groups[it] != null } - 1 }.toSet().singleOrNull()?.let(UNITS::get) ?: return emptySet()
            listOf(Quantity(u.kind, number(n) * u.size, step(n) * u.size, ClaimCheck.numbers(n)))
        } ?: quantities(t)
        return said.filter { q -> sources.any { it.kind == q.kind && same(q, it.value) } }.flatMap { it.numbers }.toSet()
    }

    /** "2 hours" is no way to say 2:15:00, though it is the nearest whole hour. */
    private fun same(q: Quantity, value: Double): Boolean = abs(q.value - value).let { it <= q.step / 2 + 1e-6 && it <= value / 100 + 1e-6 }
}
