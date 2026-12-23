package dev.contralto.core.ask

import java.time.LocalDate

/*
 * Questions about mail and calendar content, read-only. See docs/design.md ("Questions about mail and calendar").
 * Everything in here is the owner's private content: never log it, never put it into an exception message.
 */

/** One calendar entry as a list shows it. [day] null: the date is not visible. [time]: the time words on the row. */
data class EventRow(val title: String, val day: LocalDate?, val time: String, val place: String = "") {
    val key: String get() = AskText.norm(title) + "|" + day + "|" + AskText.norm(time)
}

/**
 * [reachedEnd]: the list was read from before the asked period past its end, so "nothing there" can be said.
 * [limited]: no period was asked, and the reading stopped at the usual limit of days.
 */
data class EventList(val events: List<EventRow>, val reachedEnd: Boolean, val limited: Boolean = false)

/** Why a source could not be read. Codes only: never screen text. */
enum class Trouble {
    /** Another app came to the front, or the text did not continue where it stopped. */
    SCREEN_CHANGED,
    /** The app did not open or did not show a list that is understood. */
    NOT_UNDERSTOOD,
    /** A compose screen, a draft or any other text field is in front: nothing is touched there. */
    COMPOSING,
    /** The owner is typing in the app's search. */
    SEARCH_IN_USE,
    /** The calendar shows a grid (month / week), not a list with dates. */
    NOT_A_LIST,
    SECURE,
    /** The safety rules do not let this row be opened ([SourceException.word] is the rule's word). */
    ROW_BLOCKED,
    /** The owner said no to opening it. */
    ROW_DECLINED,
    NO_APP,
}

/** [word]: the safety rule's own word (never more of the row). */
class SourceException(val trouble: Trouble, val word: String? = null) : Exception(trouble.name)

/** Answers a question from the mail: [MailByScreen] on the phone. */
interface MailReader {
    /** Trouble with the app or the model is an [AskResult] too; only STOP and a cancellation are thrown. */
    suspend fun answer(question: String): AskResult

    /** [text] as the end of a question that looked here (or was cut off while looking), with what must be said in any case. */
    fun finish(text: String, end: AskEnd): AskResult
}

interface CalendarSource {
    /** Entries of the app's list. [from], [until]: the first and the last day that matter (null: the usual limit). */
    suspend fun find(terms: List<String>, from: LocalDate, until: LocalDate?, enough: (List<EventRow>) -> Boolean): EventList
}
