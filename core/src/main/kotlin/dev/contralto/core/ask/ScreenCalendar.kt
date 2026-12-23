package dev.contralto.core.ask

import dev.contralto.core.ScreenSnapshot
import java.time.LocalDate
import java.time.LocalDateTime

/** Leaves a search with Back until the plain list is there; the gate refuses when somebody may still be typing in it. */
private suspend fun leaveSearch(gate: ReadGate, first: ScreenSnapshot, ready: (ScreenSnapshot) -> Boolean): ScreenSnapshot {
    var s = first
    repeat(4) {
        if (!AskScreens.searchShown(s)) return s
        gate.back(s)
        s = gate.settled(8) { !AskScreens.searchShown(it) && ready(it) }
    }
    if (AskScreens.searchShown(s)) throw SourceException(Trouble.SEARCH_IN_USE)
    return s
}

/** A calendar app read through its schedule / agenda list or its search. Entries are never opened. */
class ScreenCalendarSource(private val gate: ReadGate, private val now: () -> LocalDateTime) : CalendarSource {
    private fun agenda(s: ScreenSnapshot) = AskScreens.agenda(s, now())
    private fun listed(s: ScreenSnapshot) = agenda(s).rows.isNotEmpty() || AskScreens.saysEmpty(s)
    private fun handsOff(s: ScreenSnapshot) { if (AskScreens.composing(s)) throw SourceException(Trouble.COMPOSING) }

    private suspend fun plain(first: ScreenSnapshot) = leaveSearch(gate, first, ::listed)

    override suspend fun find(terms: List<String>, from: LocalDate, until: LocalDate?, enough: (List<EventRow>) -> Boolean): EventList {
        gate.open()
        var s = gate.settled(8) { listed(it) }
        handsOff(s)
        s = plain(s)
        val found = LinkedHashMap<String, EventRow>()
        fun add(rows: List<EventRow>) = rows.forEach { found.putIfAbsent(it.key, it) }
        fun all() = found.values.toList()
        for (t in terms.take(MAX_SEARCHES)) {
            val before = agenda(s).rows
            if (!gate.search(t)) break
            val r = gate.settled(10) { x -> AskScreens.saysEmpty(x) || agenda(x).rows.let { it.isNotEmpty() && it != before } }
            handsOff(r)
            add(agenda(r).rows)
            if (enough(all())) return EventList(all(), true)
            s = plain(r)
        }
        if (agenda(s).lastDay == null) {
            if (AskScreens.saysEmpty(s)) return EventList(all(), true)
            throw SourceException(Trouble.NOT_A_LIST)
        }
        // The list may have been left anywhere: first back to a day before the asked one (or its top), then only forward.
        var startSure = false
        for (i in 0 until MAX_SCREENS) {
            if (agenda(s).firstDay?.let { it < from } == true) { startSure = true; break }
            val r = gate.scroll(s, down = false)
            if (r == Scrolled.END) { startSure = true; break }
            if (r == Scrolled.FAILED) break
            val before = agenda(s).rows
            s = gate.settled(4) { true }
            handsOff(s)
            if (agenda(s).rows == before) break
        }
        var page = agenda(s)
        // Rows above the first day header of a list that starts before the asked day are older still.
        add(if (startSure && page.firstDay?.let { it < from } == true) page.rows.drop(page.topless) else page.rows)
        val last = until ?: now().toLocalDate().plusDays(DAYS_AHEAD)
        var end = false
        var limited = false
        for (i in 0 until MAX_SCREENS) {
            if (page.lastDay?.let { it > last } == true) { end = true; limited = until == null; break }
            if (terms.isNotEmpty() && enough(all())) break
            val r = gate.scroll(s)
            if (r == Scrolled.END) { end = true; break }
            if (r == Scrolled.FAILED) break
            s = gate.settled(4) { true }
            handsOff(s)
            val next = agenda(s)
            if (next.rows == page.rows && next.lastDay == page.lastDay) break
            val rows = continued(page, next)
            add(rows)
            page = AskScreens.Agenda(rows, 0, next.firstDay ?: rows.firstNotNullOfOrNull { it.day }, next.lastDay ?: page.lastDay)
        }
        return EventList(all(), end && startSure, limited)
    }

    /** Rows above the first day header get their day only from the same row on the screen before. */
    private fun continued(before: AskScreens.Agenda, next: AskScreens.Agenda): List<EventRow> {
        val top = next.rows.take(next.topless)
        val day = top.firstNotNullOfOrNull { t -> before.rows.lastOrNull { it.day != null && it.title == t.title && it.time == t.time }?.day } ?: return next.rows
        return top.map { if (it.day == null) it.copy(day = day) else it } + next.rows.drop(next.topless)
    }

    private companion object { const val MAX_SEARCHES = 2; const val MAX_SCREENS = 10; const val DAYS_AHEAD = 31L }
}
