package dev.contralto.core.ask

import dev.contralto.core.rules.CommandText
import java.time.DateTimeException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Date words (Japanese, English, some Chinese) → local time, relative to an anchor: now for a question, the sent time for
 * a mail. Ported from the tool-use measurement (resolve.py). Words that are not understood are refused, never guessed.
 * Times of another named zone are converted to the phone's zone ([Zones]); a zone that is not understood is refused.
 */
object DateWords {
    open class Unclear(message: String) : Exception(message)
    /** The date and time are understood, the time zone is not. */
    class UnknownZone : Unclear("the time zone is not known")

    /** [start] .. [end]; [allDay]: only days are known. [zoned]: converted from another zone. [relative]: 明日, next Tuesday … */
    data class Span(val start: LocalDateTime, val end: LocalDateTime?, val allDay: Boolean, val zoned: Boolean = false, val relative: Boolean = false) {
        val firstDay: LocalDate get() = start.toLocalDate()
        val lastDay: LocalDate get() = (end ?: start).toLocalDate()
    }

    private const val JW = "月火水木金土日"
    private val EW = listOf("mon", "tue", "wed", "thu", "fri", "sat", "sun")
    private val MONTHS = "jan feb mar apr may jun jul aug sep oct nov dec".split(' ').withIndex().associate { it.value to it.index + 1 }
    private const val EDAY = "(mon|tue|wed|thu|fri|sat|sun)(?:day|s|sday|nesday|rs|rsday|urday)?"
    private const val MON = "\\b(jan|feb|mar|apr|may|jun|jul|aug|sep|oct|nov|dec)[a-z]*\\.?"
    private val WEEKDAY = Regex("\\(\\s*([月火水木金土日])(?:曜日?)?(?:[・/]?祝)?\\s*\\)|([月火水木金土日])曜日?|(?:周|星期|礼拜)([一二三四五六日天])|\\b$EDAY\\b")
    private val TIMES = Regex(
        "(午前|午後|朝|昼|夕方|夜|深夜|上午|下午|晚上)?の?\\s*(\\d{1,2})\\s*[時点](?!間)(?:\\s*(半)|\\s*(\\d{1,2})\\s*分)?" +
            "|(午前|午後|am|pm)?\\s*(?<!\\d)(\\d{1,2}):(\\d{2})\\s*(am|pm)?|\\b(\\d{1,2})\\s*(am|pm)\\b|(正午|\\bnoon\\b)",
    )
    private val QUANT = "first second third fourth fifth last every each other alternate 1st 2nd 3rd 4th 5th".split(' ').toSet()
    private val BEFORE_DAY = Regex("次|今度|on|next|this|coming|by|from|until|till|to|the|at|is|and|or|for|of|in|our|it's")
    private val FILLER = Regex(
        "から|まで|より|ごろ|頃|ほど|くらい|開始|終了|スタート|次の|今度の|日間|[はにのをでとへく]|[\\s、。,.()\\[\\]〜~\\-/:;・「」?？]|\\b(?:on|at|from|to|until|till|the|of|and|for|in|next|this|coming|sharp|local|time)\\b",
    )
    private val ALL_DAY = Regex("終日|all[ -]day|全天")
    private val KANJI_NUMBER = Regex("[〇一二三四五六七八九十]+(?=[月日時点分])")
    private val DURATIONS = listOf<Pair<Regex, (MatchResult) -> Int>>(
        Regex("(\\d+)\\s*時間(半)?") to { it.groupValues[1].toInt() * 60 + if (it.groupValues[2].isEmpty()) 0 else 30 },
        Regex("(?<![\\d時:])(\\d+)\\s*分(?:間|ほど|くらい|程度)?") to { it.groupValues[1].toInt() },
        Regex("(\\d+)[\\s-]*(?:minutes?|mins?)\\b") to { it.groupValues[1].toInt() },
        Regex("(\\d+)[\\s-]*hours?\\b") to { it.groupValues[1].toInt() * 60 },
        Regex("\\b(?:an|one) hour\\b") to { _ -> 60 },
    )
    private val FULL_DATE = Regex("(\\d{4})\\s*[年/\\-]\\s*(\\d{1,2})\\s*[月/\\-]\\s*(\\d{1,2})日?")
    private val MONTH_DAY = listOf(Regex("(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]?"), Regex("(?<![\\d/])(\\d{1,2})/(\\d{1,2})(?![\\d/])"))
    private val EN_MD = Regex("$MON\\s*(\\d{1,2})(?:st|nd|rd|th)?\\b(?!\\s*(?::|am|pm))(?:,?\\s*(\\d{4}))?")
    private val EN_DM = Regex("(\\d{1,2})(?:st|nd|rd|th)?\\s+(?:of\\s+)?$MON(?:\\s*(\\d{4}))?")
    private val NEAR = listOf(
        Regex("今日|本日|今天|\\btoday\\b|\\btonight\\b") to 0, Regex("しあさって|明々後日") to 3, Regex("明後日|あさって|后天|day after tomorrow") to 2,
        Regex("明日|あした|明天|\\btomorrow\\b") to 1, Regex("一昨日|おととい|前天|day before yesterday") to -2, Regex("昨日|きのう|昨天|\\byesterday\\b") to -1,
    )
    private val WEEK_DAY = Regex("(再来週|今週|来週|翌週|先週|下周|这周|本周|上周)の?\\s*([月火水木金土日一二三四五六天])(?:曜日?)?(?![月日分時])")
    private val BARE_DAY = Regex("(?<![\\d/])(\\d{1,2})[日号](?!間)|\\bthe (\\d{1,2})(?:st|nd|rd|th)\\b(?!\\s*(?:mon|tue|wed|thu|fri|sat|sun|week))")
    private val WHOLE_WEEK = Regex("(再来週|今週|来週|先週|下周|这周|本周|上周|this week|next week|last week)(中|いっぱい|の予定|末)?")
    private val WEEKEND = Regex("(週末|this weekend|the weekend|weekend|周末)()")
    private val WHOLE_MONTH = Regex("(今月|来月|先月|这个月|下个月|this month|next month|last month)(の予定|中|いっぱい)?")
    private val RANGE_AM_PM = Regex("(?<![\\d:])(\\d{1,2})(?::(\\d{2}))?\\s*(?:-|to|〜)\\s*\\d{1,2}(?::\\d{2})?\\s*(am|pm)\\b")

    private fun clean(text: String): String {
        var t = CommandText.nfkc(text).lowercase().trim()
        t = Regex("(:\\d\\d):00(?!\\d)").replace(t) { it.groupValues[1] }
        t = KANJI_NUMBER.replace(t) { kanji(it.value) }
        t = Regex("令和\\s*(元|\\d{1,2})\\s*年").replace(t) { "${2018 + (it.groupValues[1].toIntOrNull() ?: 1)}年" }
        return t.replace('~', '〜').replace("–", "-").replace("—", "-").replace("−", "-").replace("a.m.", "am").replace("p.m.", "pm")
    }

    private fun kanji(s: String): String {
        val d = "〇一二三四五六七八九"
        fun one(x: String, empty: Int) = if (x.isEmpty()) empty else d.indexOf(x[0])
        if ('十' !in s) return s.map { d.indexOf(it) }.joinToString("")
        return (one(s.substringBefore('十'), 1) * 10 + one(s.substringAfter('十'), 0)).toString()
    }

    private class Day(val from: Int, val to: Int, val date: LocalDate, var weekday: Int? = null)

    /**
     * [strict]: every word must be understood (a question's own date words). Without it (dates found in running text)
     * only the words touching a bare weekday must be. [past]: a date without a year is the latest one, not the next.
     */
    fun resolve(text: String, anchor: LocalDateTime, strict: Boolean = false, past: Boolean = false, home: ZoneId = Zones.TOKYO): Span {
        val zone = Zones.scan(text)
        var t = clean(zone.rest)
        val base = anchor.toLocalDate()
        val monday = base.minusDays((base.dayOfWeek.value - 1).toLong())
        period(t, base, monday, strict)?.let { return it }
        var dur: Int? = null
        for ((p, f) in DURATIONS) {
            val m = p.find(t) ?: continue
            if (dur == null) { dur = f(m); t = t.replaceRange(m.range, " ") }
        }
        val days = ArrayList<Day>()
        var relative = false
        fun taken(m: MatchResult) = days.any { it.from <= m.range.last && m.range.first < it.to }
        fun add(m: MatchResult, d: LocalDate) { days += Day(m.range.first, m.range.last + 1, d) }
        fun ymd(y: String, mo: Int, d: Int): LocalDate = try {
            val r = LocalDate.of(y.toIntOrNull() ?: base.year, mo, d)
            when {
                y.isNotEmpty() -> r
                past -> if (r > base) LocalDate.of(base.year - 1, mo, d) else r
                r >= base -> r
                else -> LocalDate.of(base.year + 1, mo, d)
            }
        } catch (_: DateTimeException) { throw Unclear("no such date") }
        FULL_DATE.findAll(t).forEach { m -> add(m, ymd(m.groupValues[1], m.groupValues[2].toInt(), m.groupValues[3].toInt())) }
        for (p in MONTH_DAY) p.findAll(t).forEach { m -> if (!taken(m)) add(m, ymd("", m.groupValues[1].toInt(), m.groupValues[2].toInt())) }
        EN_MD.findAll(t).forEach { m -> if (!taken(m)) add(m, ymd(m.groupValues[3], MONTHS.getValue(m.groupValues[1]), m.groupValues[2].toInt())) }
        EN_DM.findAll(t).forEach { m -> if (!taken(m)) add(m, ymd(m.groupValues[3], MONTHS.getValue(m.groupValues[2]), m.groupValues[1].toInt())) }
        for ((p, n) in NEAR) p.findAll(t).forEach { m -> if (!taken(m)) { add(m, base.plusDays(n.toLong())); relative = true } }
        WEEK_DAY.findAll(t).forEach { m ->
            if (!taken(m)) { add(m, monday.plusDays(7L * weeks(m.groupValues[1]) + weekday(m.groupValues[2]))); relative = true }
        }
        BARE_DAY.findAll(t).forEach { m ->
            if (taken(m)) return@forEach
            val n = (m.groupValues[1] + m.groupValues[2]).toInt()
            val b0 = days.filter { it.from < m.range.first }.maxByOrNull { it.from }?.date ?: base
            val d = try {
                b0.withDayOfMonth(1).let { first -> first.withDayOfMonth(n).let { if (it < b0 && !past) first.plusMonths(1).withDayOfMonth(n) else it } }
            } catch (_: DateTimeException) { throw Unclear("no such date") }
            add(m, d)
        }
        days.sortBy { it.from }
        for (m in WEEKDAY.findAll(t).toList()) {
            if (taken(m)) continue
            val g = m.groupValues
            val w = (g[1] + g[2] + g[3]).takeIf { it.isNotEmpty() }?.let { weekday(it) } ?: EW.indexOf(g[4])
            val near = days.firstOrNull { m.range.first - it.to in -1..3 || it.from - (m.range.last + 1) in 0..3 }
            if (near != null) { near.weekday = w; continue }
            if (days.isNotEmpty()) continue
            // 第3月曜, 毎週月曜, every Monday are not simply the next one.
            val before = Regex("[\\s(（]*の?[\\s(（]*$").replace(t.substring(0, m.range.first), "")
            val word = Regex("[a-z0-9']+$|[^\\x00-\\x7fぁ-ん、。「」〜・]+$").find(before)?.value
            val plain = word != null && word[0] in 'a'..'z' && !strict && word !in QUANT
            if (word != null && !plain && !BEFORE_DAY.matches(word)) throw Unclear("the word '$word' before the weekday is not known")
            if (Regex("^\\s*(?:after next|of\\b)").containsMatchIn(t.substring(m.range.last + 1))) throw Unclear("the words after the weekday are not known")
            val ahead = Math.floorMod(w - (base.dayOfWeek.value - 1), 7)
            add(m, if (past) base.minusDays(Math.floorMod(-ahead, 7).toLong()) else base.plusDays((if (ahead == 0) 7 else ahead).toLong()))
            relative = true
        }
        for (d in days) d.weekday?.let { w ->
            if (d.date.dayOfWeek.value - 1 != w) throw Unclear("${d.date} is a ${EW[d.date.dayOfWeek.value - 1]}, but the text says ${EW[w]}")
        }
        if (days.isEmpty()) throw Unclear("no date found")
        val b = StringBuilder(t)
        for (d in days) for (i in d.from until d.to) b.setCharAt(i, ' ')
        val rest = b.toString()
        var ts = times(rest)
        RANGE_AM_PM.find(rest)?.let { m ->
            val h = m.groupValues[1].toInt()
            ts = listOf((if (m.groupValues[3] == "pm" && h < 12) h + 12 else h) to (m.groupValues[2].toIntOrNull() ?: 0)) + ts.takeLast(1)
        }
        val first = days.first().date
        val last = days.last().date
        if (strict) strictCheck(rest, first, last)
        var zoned = false
        fun at(d: LocalDate, x: Pair<Int, Int>): LocalDateTime {
            val written = d.atStartOfDay().plusHours(x.first.toLong()).plusMinutes(x.second.toLong())
            return (zone.toHome(written, home) ?: throw UnknownZone()).also { if (it != written) zoned = true }
        }
        if (ts.isEmpty() || ALL_DAY.containsMatchIn(t)) return Span(first.atStartOfDay(), last.takeIf { it != first }?.atStartOfDay(), true, relative = relative)
        val s = at(first, ts[0])
        val e = if (ts.size > 1) at(last, ts[1]) else dur?.let { s.plusMinutes(it.toLong()) }
        if (e != null && e <= s) throw Unclear("the end is not after the start")
        return Span(s, e, false, zoned, relative)
    }

    private fun weeks(w: String) = when (w) { "来週", "翌週", "下周", "next week" -> 1; "再来週" -> 2; "先週", "上周", "last week" -> -1; else -> 0 }
    private fun weekday(c: String): Int = JW.indexOf(c).takeIf { it >= 0 } ?: "一二三四五六日天".indexOf(c).let { if (it == 7) 6 else it }

    /** 今週 / 来週 / 今週末 / 来月 as a whole; null when a weekday or a date narrows it. */
    private fun period(t: String, base: LocalDate, monday: LocalDate, strict: Boolean): Span? {
        if (WEEK_DAY.containsMatchIn(t) || WEEKDAY.containsMatchIn(t) || t.any { it.isDigit() }) return null
        fun span(m: MatchResult, a: LocalDate, b: LocalDate): Span {
            if (strict && FILLER.replace(t.replaceRange(m.range, " "), " ").isNotBlank()) throw Unclear("the words in '$t' are not all known")
            return Span(a.atStartOfDay(), b.atStartOfDay(), true, relative = true)
        }
        (WHOLE_WEEK.find(t) ?: WEEKEND.find(t))?.let { m ->
            val a = monday.plusDays(7L * weeks(m.groupValues[1]))
            return if (m.groupValues[2] == "末" || WEEKEND.matches(m.value)) span(m, a.plusDays(5), a.plusDays(6)) else span(m, a, a.plusDays(6))
        }
        WHOLE_MONTH.find(t)?.let { m ->
            val n = when (m.groupValues[1]) { "来月", "下个月", "next month" -> 1L; "先月", "last month" -> -1L; else -> 0L }
            val a = base.withDayOfMonth(1).plusMonths(n)
            return span(m, a, a.plusMonths(1).minusDays(1))
        }
        return null
    }

    /** Times as (hour, minute); the hour may pass 24 (25時). */
    private fun times(rest: String): List<Pair<Int, Int>> {
        val out = ArrayList<Pair<Int, Int>>()
        var last: String? = null
        for (m in TIMES.findAll(rest)) {
            val g = m.groupValues
            var h: Int; val mi: Int; val ap: String
            when {
                g[11].isNotEmpty() -> { h = 12; mi = 0; ap = "" }
                g[2].isNotEmpty() -> { h = g[2].toInt(); mi = if (g[3].isNotEmpty()) 30 else g[4].toIntOrNull() ?: 0; ap = g[1] }
                g[6].isNotEmpty() -> { h = g[6].toInt(); mi = g[7].toInt(); ap = g[5].ifEmpty { g[8] } }
                else -> { h = g[9].toInt(); mi = 0; ap = g[10] }
            }
            val pm = ap.startsWith("p") || ap in setOf("午後", "夕方", "夜", "下午", "晚上") || (ap == "昼" && h < 10)
            val am = ap.startsWith("a") || ap in setOf("午前", "朝", "上午")
            val carried = ap.isEmpty() && last == "pm" && h < 12 && out.isNotEmpty() && h + 12 > out.last().first // 午後3時から4時
            if ((pm || carried) && h < 12) h += 12 else if (am && h == 12) h = 0
            last = if (pm || carried) "pm" else null
            if (h > 30 || mi > 59) throw Unclear("no such time")
            out += h to mi
        }
        return out
    }

    private fun strictCheck(rest: String, first: LocalDate, last: LocalDate) {
        var left = TIMES.replace(rest, "§")
        if (Regex("\\b(?:am|pm)\\b|\\d(?:am|pm)").containsMatchIn(rest)) left = Regex("(?<![\\d:§])\\d{1,2}(?::\\d{2})?(?=\\s*(?:-|to|〜)\\s*§)").replace(left, " ")
        val days = ChronoUnit.DAYS.between(first, last) + 1
        left = left.replace("${days}日間", " ")
        left = ALL_DAY.replace(WEEKDAY.replace(left, " "), " ")
        left = FILLER.replace(left, " ").replace("§", " ").trim()
        if (left.isNotEmpty()) throw Unclear("the word '${left.split(Regex("\\s+")).first()}' is not known")
    }

    private val ROW_TIME = Regex("^(?:午前|午後)?\\s*\\d{1,2}:\\d{2}\\s*(?:am|pm)?$")
    private val ROW_SHAPE = Regex(
        "^(?:(?:\\d{4}\\s*[年/\\-.]\\s*)?\\d{1,2}\\s*[月/\\-.]\\s*\\d{1,2}日?|$MON\\s*\\d{1,2}(?:,?\\s*\\d{4})?|\\d{1,2}\\s+$MON(?:\\s*\\d{4})?" +
            "|昨日|今日|昨天|今天|yesterday|today|[月火水木金土日](?:曜日?)?|$EDAY)" +
            "\\s*(?:\\(?[月火水木金土日](?:曜日?)?\\)?|,?\\s*$EDAY)?[,、]?\\s*(?:at\\s*)?(?:(?:午前|午後)?\\s*\\d{1,2}:\\d{2}\\s*(?:am|pm)?)?$",
    )
    private val AGO = Regex("\\s*[(（]\\d+\\s*(?:日|時間|分|days?|hours?|minutes?|mins?)\\s*(?:前|ago)[)）]")
    private val LEADING_DAY = Regex("^$EDAY,\\s*")

    /** When a mail was sent, from a list row or a mail header (「14:05」, 「昨日」, "Dec 18", 「12月18日 14:05 (2 日前)」): always in the past. */
    fun sent(text: String, now: LocalDateTime): LocalDateTime? {
        if (text.length > 40) return null
        val t = LEADING_DAY.replace(AGO.replace(clean(text), ""), "").trim()
        if (ROW_TIME.matches(t)) {
            val x = runCatching { times(t).single() }.getOrNull()?.takeIf { it.first < 24 } ?: return null
            return now.toLocalDate().atTime(LocalTime.of(x.first, x.second))
        }
        if (!ROW_SHAPE.matches(t)) return null
        // Some lists write only 「金」.
        return runCatching { resolve(if (t.length == 1) "${t}曜" else t.replace('.', '/'), now, past = true).start }.getOrNull()
    }

    /** Only a time of day: which day it was is written elsewhere, or it is today. */
    fun timeOnly(text: String): Boolean = text.length <= 40 && ROW_TIME.matches(clean(text).trim())
}
