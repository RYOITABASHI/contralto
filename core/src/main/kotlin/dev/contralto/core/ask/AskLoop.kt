package dev.contralto.core.ask

import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.CommandText
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

data class AskMessage(val role: String, val content: String)

/** One chat completion. Implementations must be cancellable while they wait. */
fun interface AskModel {
    suspend fun reply(messages: List<AskMessage>): String
}

/** The model endpoint did not answer. Never carries content. */
class AskModelException(val code: String) : Exception(code)

enum class AskEnd { ANSWERED, NOTHING, GAVE_UP, TROUBLE, MODEL_FAILED }

/** [speech] is the owner's mail content: speak it, never log or keep it. The numbers are safe for metrics. */
data class AskResult(val speech: String, val end: AskEnd, val steps: Int, val modelMs: Long, val opened: Int, val held: List<String>,
    /** Nothing fitted, no mail was opened and the question was only taken for one about the mail: the usual path may have it. */
    val passOn: Boolean = false,
)

/**
 * The read-only question loop. The model may call find_events, look_in_mail, ask_user and answer; there is no other tool, so
 * nothing it writes can change anything. For the calendar it never writes what is spoken: it points at an entry the app read,
 * and the app says it. The mail is answered by [mail], which reads the mail app's screens.
 */
class AskLoop(
    private val model: AskModel,
    private val mail: MailReader?,
    private val calendar: CalendarSource?,
    private val lang: Lang,
    private val now: LocalDateTime,
    /** Asks the owner and returns the answer, or null. */
    private val askOwner: suspend (String) -> String?,
    private val checkStop: () -> Unit = {},
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxSteps: Int = MAX_STEPS,
    /** The phone's zone: [now] and every time that is spoken. */
    private val home: ZoneId = Zones.TOKYO,
    /**
     * False: only the model thinks that this is about the owner's mail ([AskSorter]). Then "nothing found" is not an
     * answer ([AskResult.passOn]).
     */
    private val sure: Boolean = true,
) {
    private val say = AskSpeech.of(lang, now.toLocalDate(), home)
    private class Hold(val code: String, message: String) : Exception(message)

    private val events = LinkedHashMap<String, EventRow>()
    private val scores = HashMap<String, Double>()
    private val held = ArrayList<String>()
    private var command = ""
    private var show: Set<Private> = emptySet()
    private var lookedMail = false
    private var lookedCalendar = false
    private var calendarEnd = true
    private var chosen: String? = null
    private var asked = false
    private var noneHeld = false
    /** The people and companies of the question: an answer must be from or about one of them. */
    private var people: Set<String> = emptySet()
    private var missingHeld = false
    private var company: Set<String> = emptySet()
    private var companyHeld = false
    private var moved = false
    private var modelMs = 0L
    private var steps = 0
    // What every answer must admit about the looking itself.
    private var calendarLimited = false
    private var undated = false

    suspend fun run(question: String): AskResult {
        command = CommandText.nfkc(question).trim()
        show = MailCleaner.asked(command)
        people = AskPeople.named(command, lang)
        company = AskPeople.company(command, lang)
        if (mail != null && (calendar == null || AskRouter.namesMail(command) && !AskRouter.namesCalendar(command))) { lookedMail = true; return mail.answer(command) }
        val messages = arrayListOf(AskMessage("system", AskPrompt.SYSTEM), AskMessage("user", AskPrompt.first(command, now, home)))
        val calls = HashMap<String, Int>()
        while (steps < maxSteps) {
            checkStop()
            steps++
            val t0 = clock()
            val raw = try {
                model.reply(trim(messages))
            } catch (e: CancellationException) { throw e } catch (e: AskModelException) { return result(say.serverFailed, AskEnd.MODEL_FAILED) } catch (e: SourceException) { moved = e.trouble == Trouble.SCREEN_CHANGED; return result(say.trouble(e), AskEnd.TROUBLE) } finally { modelMs += clock() - t0 }
            checkStop()
            messages += AskMessage("assistant", raw.take(1500))
            val back = try {
                val args = AskJson.parse(raw) ?: throw Hold("format", "reply with one valid JSON object: {\"tool\":\"...\",\"args\":{...}}")
                val tool = args.text("tool") ?: throw Hold("format", "the key \"tool\" is missing.")
                val call = JsonObject(args.filterKeys { it != "note" }).toString()
                val n = (calls[call] ?: 0) + 1
                calls[call] = n
                val answering = tool == "answer"
                if (n >= if (answering) 5 else 3) return result(say.gaveUp, AskEnd.GAVE_UP)
                // The same answer may be right after one more look; the same look never brings anything new.
                if (n == 2 && !answering) throw Hold("repeat", "you already made this call. Its result is above. Do something else, or answer.")
                when (tool) {
                    "find_events" -> {
                        val found = findEvents(args)
                        freeDay?.let { return result(it, AskEnd.NOTHING) }
                        found
                    }
                    "look_in_mail" -> {
                        val src = mail ?: throw Hold("no mail app", "no mail app is set. Use find_events, or answer {\"none\":true}.")
                        if (lookedMail) throw Hold("repeat", "the mail was already searched. Use find_events, or answer.")
                        lookedMail = true
                        val r = src.answer(command)
                        if (r.end != AskEnd.NOTHING) return added(r)
                        if (lookedCalendar && events.isEmpty()) return result(nothing().first, AskEnd.NOTHING)
                        "nothing in the mail." + if (lookedCalendar) " Answer with an entry that fits, or {\"none\":true}." else " Use find_events."
                    }
                    "ask_user" -> askUser(args) ?: return result(say.unclearChoice, AskEnd.GAVE_UP)
                    "answer" -> return answer(args).let { (t, e) -> result(t, e) }
                    else -> throw Hold("tool", "there is no tool '${tool.take(30)}'. Only find_events, look_in_mail, ask_user, answer.")
                }
            } catch (e: Hold) {
                held += e.code
                "Error: ${e.message}"
            } catch (e: SourceException) {
                moved = e.trouble == Trouble.SCREEN_CHANGED
                return result(say.trouble(e), AskEnd.TROUBLE)
            }
            messages += AskMessage("user", "Result: $back")
        }
        return result(say.gaveUp, AskEnd.GAVE_UP)
    }

    /** The end of the question; the mail reader adds what must be said about the mails it opened. */
    private fun result(text: String, end: AskEnd): AskResult =
        if (lookedMail) added(mail!!.finish(text, end)) else AskResult(text, end, steps, modelMs, 0, held.toList(), passOn = !sure && end != AskEnd.ANSWERED && !moved)

    private fun added(r: AskResult) = r.copy(steps = r.steps + steps, modelMs = r.modelMs + modelMs, held = held + r.held)

    /** The answer of a question that was cut off (a time limit), with what must be said in any case. */
    fun cutOff(text: String, end: AskEnd): AskResult = result(text, end)

    // ---- tools

    /** Is this entry neither with nor about a person or company of the question? */
    private fun aboutSomebodyElse(id: String): Boolean {
        val e = events.getValue(id)
        if (people.isEmpty() || people.any { AskText.nameScore(it, e.title) >= 0.6 }) return false
        val text = AskText.norm("${e.title} ${e.place}")
        return people.flatMap { listOfNotNull(it, NameReadings.withoutWith(it)) + NameReadings.spellings(it) }.none { AskText.wordScore(it, text) >= 0.6 }
    }

    private fun somebodyElse(id: String): Hold {
        missingHeld = true
        return Hold("somebody else", "$id is not with or about ${people.joinToString(" ")}. ${if (mail != null && !lookedMail) "Use look_in_mail, o" else "O"}r answer {\"none\":true}.")
    }

    /** Said at once when the question is only about the plans of certain days and the calendar, read to its end, has none. */
    private var freeDay: String? = null

    /** 「明日の予定は？」: the calendar and days, and nothing else (no person, no topic, no mail). */
    private fun onlyDays(): Boolean = AskRouter.namesCalendar(command) && !AskRouter.namesMail(command) && people.isEmpty() && company.isEmpty() &&
        AskText.words(command).all { w -> AskRouter.namesCalendar(w) || dateWords(w) != null }

    private suspend fun findEvents(a: JsonObject): String {
        val src = calendar ?: throw Hold("no calendar app", "no calendar app is set. Use look_in_mail, or answer {\"none\":true}.")
        val words = grounded(AskText.words(a.text("query")))
        val span = a.text("when")?.let { dateWords(it) }
        fun score(e: EventRow) = AskText.score(words, "", "${e.title} ${e.place}")
        val terms = (words.take(1) + words.flatMap { NameReadings.spellings(it) + AskText.synonyms(it) }).distinct()
        val list = src.find(terms, span?.firstDay ?: now.toLocalDate(), span?.lastDay) { got -> words.isNotEmpty() && got.any { score(it) >= GOOD } }
        lookedCalendar = true
        calendarEnd = list.reachedEnd
        calendarLimited = list.limited
        val today = now.toLocalDate()
        val inTime = list.events.filter { e -> if (span == null) e.day == null || e.day >= today || words.isNotEmpty() else e.day != null && e.day >= span.firstDay && e.day <= span.lastDay }
        // An entry without a visible date may or may not be on the asked day: it is not shown as an answer, but said.
        undated = span != null && list.events.any { it.day == null && score(it) >= 0.45 }
        val hits = inTime.filter { score(it) >= 0.45 }.sortedWith(compareByDescending<EventRow> { Math.round(score(it) * 10) }.thenBy { it.day ?: LocalDate.MAX })
        val shown = if (words.isEmpty()) hits.sortedBy { it.day ?: LocalDate.MAX } else hits
        if (inTime.isEmpty() && words.isEmpty() && span != null && calendarEnd && !undated && onlyDays()) freeDay = say.noEvents(span.firstDay, span.lastDay)
        if (shown.isEmpty()) return "0 entries${if (span != null) " on the asked days" else ""}. ${if (mail != null && !lookedMail) "The plan may be in a mail: use look_in_mail." else "Try other words once, or answer {\"none\":true}."}"
        return "${shown.size} entries${if (shown.size > MAX_EVENTS) ", first $MAX_EVENTS shown" else ""}:\n" + shown.take(MAX_EVENTS).joinToString("\n") { e ->
            val id = events.entries.firstOrNull { it.value.key == e.key }?.key ?: "e${events.size + 1}".also { events[it] = e }
            scores[id] = if (words.isEmpty()) 1.0 else score(e)
            fun c(t: String) = MailCleaner.mask(MailCleaner.removeAddressed(listOf(t)).first.single(), show).take(60)
            "[$id] ${e.day?.let { AskPrompt.stamp(it.atStartOfDay()).dropLast(6) } ?: "date not visible"} | ${c(e.time)} | ${c(e.title)}${if (e.place.isBlank()) "" else " | place: ${c(e.place)}"}"
        }
    }

    private suspend fun askUser(a: JsonObject): String? {
        val ids = (a.list("ids").ifEmpty { a.list("options") }).filter { it in events }.distinct().take(4)
        if (ids.size < 2) throw Hold("args", "ask_user needs the ids of at least two entries that you found.")
        if (asked) throw Hold("asked", "the user was already asked. Go on with ${chosen ?: "the best one"}.")
        asked = true
        val options = ids.map { say.option(events.getValue(it)) }
        val reply = askOwner(say.which(options)) ?: return null
        checkStop()
        val pick = choose(reply, ids, options) ?: return null
        chosen = pick
        return "the user means $pick."
    }

    private fun choose(reply: String, ids: List<String>, options: List<String>): String? {
        val r = CommandText.nfkc(reply).lowercase()
        val order = listOf(Regex("(?:^|\\D)1(?:\\D|$)|一番目|一つ目|ひとつ目|最初|いちばん|^一番|first|\\bone\\b|第一"), Regex("(?:^|\\D)2(?:\\D|$)|二番|二つ目|ふたつ目|次の|second|\\btwo\\b|第二"), Regex("(?:^|\\D)3(?:\\D|$)|三番|三つ目|みっつ目|third|\\bthree\\b|第三"), Regex("(?:^|\\D)4(?:\\D|$)|四番|四つ目|fourth|\\bfour\\b|第四"))
        val words = AskText.words(reply)
        val s = ids.indices.map { i -> if (words.isEmpty()) 0.0 else words.sumOf { w -> AskText.wordScore(w, AskText.norm(options[i])) } / words.size }
        val best = s.max()
        if (best >= 0.5 && s.count { it > best - 0.1 } == 1) return ids[s.indexOf(best)]
        val n = order.indices.filter { it < ids.size && order[it].containsMatchIn(r) }
        return n.singleOrNull()?.let { ids[it] }
    }

    // ---- the answer

    private fun answer(a: JsonObject): Pair<String, AskEnd> {
        if ((a["none"] as? JsonPrimitive)?.let { it.booleanOrNull == true || it.contentOrNull == "true" } == true) return none()
        val ids = a.list("source").ifEmpty { a.list("id") }
        if (ids.isEmpty()) throw Hold("source", "answer needs the source: the id of an entry, or {\"none\":true}.")
        ids.firstOrNull { it !in events }?.let { throw Hold("id", "there is no source '${it.take(10)}'. Look it up first.") }
        val field = a.text("field")?.lowercase().let { f -> when (f) { "place", "location", "where" -> AskField.PLACE; "list" -> AskField.LIST; else -> AskField.TIME } }
        if (ids.size > 1 || field == AskField.LIST) return list(ids)
        val id = ids[0]
        // Another person's meeting must never be spoken as the answer to a question about this one.
        if (aboutSomebodyElse(id)) return if (!missingHeld) throw somebodyElse(id) else nothing()
        ambiguous(id)?.let { throw Hold("ambiguous", "these fit the question equally well: ${it.joinToString(", ")}. Use ask_user with these ids.") }
        if (companyMissing(id) && !companyHeld) {
            companyHeld = true
            throw Hold("company", "$id does not show ${company.joinToString(" ")}; it may be another person of that name. Look for one that does, or answer again: the app will say it.")
        }
        return event(events.getValue(id), field) + (if (companyMissing(id)) sep() + say.companyNotSeen(company.joinToString(" ").take(AskSpeech.NAME)) else "") to AskEnd.ANSWERED
    }

    private fun companyMissing(id: String): Boolean = events.getValue(id).let { e -> AskText.norm("${e.title} ${e.place}").let { t -> company.any { AskText.wordScore(it, t) < 0.6 } } }

    private fun clean(t: String) = say.safe(t, 80, show)

    private fun none(): Pair<String, AskEnd> {
        if (!lookedMail && !lookedCalendar) throw Hold("not looked", "look it up first with look_in_mail or find_events.")
        if (!noneHeld) {
            noneHeld = true
            val good = scores.filter { (id, s) -> s >= GOOD && !aboutSomebodyElse(id) && AskText.words(command).isNotEmpty() }.keys
            if (good.isNotEmpty()) throw Hold("none", "${good.take(3).joinToString(", ")} fits the words of the question. Look at it before you say there is nothing.")
            if (mail != null && !lookedMail && !AskRouter.namesCalendar(command)) throw Hold("none", "use look_in_mail too.")
            if (calendar != null && !lookedCalendar && !AskRouter.namesMail(command)) throw Hold("none", "look in the calendar too with find_events.")
        }
        return nothing()
    }

    private fun nothing(): Pair<String, AskEnd> = (listOf(say.nothing(lookedMail, lookedCalendar)) + calendarNotes()).joinToString(sep()) to AskEnd.NOTHING

    private fun calendarNotes(): List<String> = listOfNotNull(
        say.calendarNotToEnd.takeIf { lookedCalendar && !calendarEnd }, say.calendarLimit.takeIf { calendarLimited }, say.undatedLeft.takeIf { undated },
    )

    private fun list(all: List<String>): Pair<String, AskEnd> {
        val ids = all.filter { !aboutSomebodyElse(it) }
        if (ids.isEmpty()) return if (!missingHeld) throw somebodyElse(all[0]) else nothing()
        val es = ids.mapNotNull { events[it] }.sortedWith(compareBy({ it.day ?: LocalDate.MAX }, { clock(it.time) }, { it.time }))
        return (listOf(say.eventList(es.take(SPOKEN_ROWS).map(::shown), es.size - SPOKEN_ROWS)) + calendarNotes()).joinToString(sep()) to AskEnd.ANSWERED
    }

    /** The first clock time on a row in minutes ("9:00" before "13:00"); all-day entries come first. */
    private fun clock(t: String): Int {
        val m = CLOCK.find(t) ?: return -1
        val h = m.groupValues[1].toInt()
        val pm = AFTERNOON.find(t)?.let { it.range.first < m.range.first || it.range.first - m.range.last <= 3 } == true
        return (if (pm && h < 12) h + 12 else h) * 60 + (m.groupValues[2].toIntOrNull() ?: 0)
    }
    private val CLOCK = Regex("(\\d{1,2})[:時点](\\d{2})?")
    private val AFTERNOON = Regex("午後|下午|\\bp\\.?m\\b|(?<=\\d)pm\\b", RegexOption.IGNORE_CASE)

    private fun shown(e: EventRow) = e.copy(title = clean(e.title), place = clean(e.place), time = clean(e.time))

    private fun event(e: EventRow, f: AskField): String {
        val shown = shown(e)
        return when (f) {
            AskField.PLACE -> if (e.place.isBlank()) throw Hold("no place", "the entry shows no place. Look in the mail, or answer with its time.") else say.event(f, shown.place, shown)
            else -> say.eventList(listOf(shown), 0)
        }
    }

    private fun sep() = if (lang == Lang.EN) " " else ""

    // ---- checks

    /** Other entries that fit exactly as well as the chosen one, when the question does not say which. */
    private fun ambiguous(id: String): List<String>? {
        if (asked || LATEST.containsMatchIn(command) || AskText.words(command).isEmpty()) return null
        val words = AskText.words(command)
        val e = events.getValue(id)
        val s = AskText.score(words, "", "${e.title} ${e.place}")
        val same = events.filter { (_, x) -> AskText.norm(x.title) != AskText.norm(e.title) && s >= GOOD && AskText.score(words, "", "${x.title} ${x.place}") >= s - 0.04 }.keys
        return if (same.isEmpty()) null else (listOf(id) + same).take(4)
    }

    /** Query words must come from the question (also by reading, synonym or sound): other people must not steer what is looked for. */
    private fun grounded(words: List<String>): List<String> {
        val cmd = AskText.norm(command)
        val own = AskText.words(command)
        return words.filter { w -> w in cmd || AskText.wordScore(w, cmd) >= 0.5 || own.any { o -> AskText.nameScore(w, o) >= 0.6 || AskText.wordScore(o, w) >= 0.5 } }
    }

    /** Date words of a call: understood completely or refused. Words without any date are ignored. */
    private fun dateWords(t: String): DateWords.Span? = try {
        DateWords.resolve(t, now, strict = true, home = home)
    } catch (e: DateWords.Unclear) {
        if (e.message == "no date found") null else throw Hold("date", "the date words are not understood (${e.message}). Copy the date words from the question, or leave out when.")
    }

    // ---- messages

    /** Old results are shortened when the conversation grows past what the server's context holds. */
    private fun trim(messages: MutableList<AskMessage>): List<AskMessage> {
        var total = messages.sumOf { tokens(it.content) }
        for (i in 2 until messages.size - 2) {
            if (total <= CONTEXT_TOKENS) break
            val m = messages[i]
            if (m.role != "user" || m.content.length < 400) continue
            total -= tokens(m.content)
            messages[i] = m.copy(content = m.content.lineSequence().filter { it.startsWith("Result") || it.startsWith("[e") }.joinToString("\n").take(700) + "\n(shortened)")
            total += tokens(messages[i].content)
        }
        return messages.toList()
    }

    private fun tokens(t: String): Int { val ascii = t.count { it.code < 128 }; return (ascii / 3.2 + (t.length - ascii) * 0.95).toInt() + 4 }

    private fun JsonObject.text(k: String) = AskJson.text(this, k)
    private fun JsonObject.list(k: String): List<String> = when (val v: JsonElement? = this[k]) {
        is JsonArray -> v.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
        is JsonPrimitive -> v.contentOrNull?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() && it != "null" }.orEmpty()
        else -> emptyList()
    }

    companion object {
        const val MAX_STEPS = 10
        const val MAX_EVENTS = 12
        const val SPOKEN_ROWS = 5
        const val CONTEXT_TOKENS = 5000
        private const val GOOD = 0.85
        private val LATEST = Regex("最新|最近|一番新しい|最後の|次の|次は|今度の|\\b(?:latest|newest|last|most recent|next)\\b|最新的|下一", RegexOption.IGNORE_CASE)
    }
}

/** The one JSON object of a reply. */
internal object AskJson {
    /** Its keys and those of "args" in one object, or null when [raw] holds no valid one. */
    fun parse(raw: String): JsonObject? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0; var quoted = false; var end = -1; var i = start
        while (i < raw.length) {
            val c = raw[i]
            if (quoted) { if (c == '\\') i++ else if (c == '"') quoted = false } else when (c) { '"' -> quoted = true; '{' -> depth++; '}' -> if (--depth == 0) { end = i; break } }
            i++
        }
        if (end < 0) return null
        val o = runCatching { Json.parseToJsonElement(raw.substring(start, end + 1)) as? JsonObject }.getOrNull() ?: return null
        val args = (o["args"] ?: o["arguments"]) as? JsonObject ?: JsonObject(emptyMap())
        val tool = o["tool"] ?: o["name"]
        return JsonObject(args + o.filterKeys { it != "args" && it != "arguments" && it != "name" } + listOfNotNull(tool?.let { "tool" to it }))
    }

    fun text(o: JsonObject, k: String): String? = (o[k] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() && it != "null" }
}
