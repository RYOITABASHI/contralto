package dev.contralto.core.ask

import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

/** One occurrence as Android's calendar store has it. All-day entries are midnight to midnight in UTC; [endMs] is the first moment after it. */
data class CalendarEntry(val title: String, val beginMs: Long, val endMs: Long, val allDay: Boolean, val place: String = "")

/** [complete] false: a calendar that was read is not kept up to date on this phone, so "nothing there" needs a warning. */
data class CalendarEntries(val entries: List<CalendarEntry>, val complete: Boolean = true)

/**
 * The calendar read from Android's calendar store instead of an app's screen: nothing is opened. [read] gets the first
 * and the last day and may return entries around them; null = the store could not be read (never "no entries").
 */
class DirectCalendarSource(
    private val zone: ZoneId,
    private val allDayWord: String,
    private val read: suspend (LocalDate, LocalDate) -> CalendarEntries?,
) : CalendarSource {
    override suspend fun find(terms: List<String>, from: LocalDate, until: LocalDate?, enough: (List<EventRow>) -> Boolean): EventList {
        val last = until ?: from.plusDays(DAYS_AHEAD)
        val got = read(from, last) ?: throw SourceException(Trouble.NO_APP)
        val rows = got.entries.sortedBy { it.beginMs }.flatMap { e ->
            val (a, b) = span(e)
            val end = lastDay(a, b)
            val first = maxOf(a.toLocalDate(), from)
            val stop = minOf(end, last)
            // A question about days gets one row for each day; one about a certain entry gets the entry once.
            val days = if (terms.isEmpty()) generateSequence(first) { it.plusDays(1) }.takeWhile { it <= stop }.toList() else listOf(first).filter { it <= stop }
            days.map { d -> EventRow(e.title.trim(), d, if (terms.isEmpty()) onDay(e, a, b, d) else whole(e, a, b, end), e.place.trim()) }
        }
        return EventList(rows.distinctBy { it.key + "|" + it.place }, got.complete, limited = until == null)
    }

    private fun span(e: CalendarEntry): Pair<LocalDateTime, LocalDateTime> {
        val z = if (e.allDay) ZoneOffset.UTC else zone
        fun at(ms: Long) = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), z)
        return at(e.beginMs) to at(maxOf(e.beginMs, e.endMs))
    }

    /** An entry that ends at midnight does not touch the day that begins there. */
    private fun lastDay(a: LocalDateTime, b: LocalDateTime): LocalDate =
        if (b > a && b.toLocalTime() == LocalTime.MIDNIGHT) b.toLocalDate().minusDays(1) else b.toLocalDate()

    private fun clock(t: LocalDateTime) = "%d:%02d".format(java.util.Locale.ROOT, t.hour, t.minute)

    private fun onDay(e: CalendarEntry, a: LocalDateTime, b: LocalDateTime, d: LocalDate): String {
        if (a == b && !e.allDay) return clock(a)
        val start = if (a.toLocalDate() == d) clock(a) else "0:00"
        val end = if (b.toLocalDate() == d) clock(b) else "24:00"
        return if (e.allDay || (start == "0:00" && end == "24:00")) allDayWord else "$start-$end"
    }

    private fun whole(e: CalendarEntry, a: LocalDateTime, b: LocalDateTime, end: LocalDate): String {
        if (end == a.toLocalDate()) return onDay(e, a, b, end)
        fun day(d: LocalDate) = "${d.monthValue}/${d.dayOfMonth}"
        return if (e.allDay) "${day(a.toLocalDate())}-${day(end)}" else "${day(a.toLocalDate())} ${clock(a)} - ${day(b.toLocalDate())} ${clock(b)}"
    }

    private companion object { const val DAYS_AHEAD = 31L }
}
