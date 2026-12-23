package dev.contralto.core.ask

import dev.contralto.core.Action
import dev.contralto.core.Direction
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import java.time.LocalDateTime

/** What a scroll did. Only [END] means that there is no more: a scroll that failed says nothing about the rest. */
enum class Scrolled { MOVED, END, FAILED }

/**
 * A view as it was on the screen that was read. Lists recycle their views, so right before an action the live view must
 * still be this one: same class, same view id, same texts.
 */
data class Target(val nodeId: Int, val className: String?, val viewId: String?, val labels: List<String>) {
    fun matches(className: String?, viewId: String?, labels: List<String>) = className == this.className && viewId == this.viewId && labels == this.labels

    companion object {
        fun of(s: ScreenSnapshot, n: UiNode) = Target(n.id, n.className, n.resourceId, ScreenTree(s).subtree(n).flatMap { texts(it.text, it.contentDescription) })

        /** The texts of one view, in the form both sides compare. */
        fun texts(text: CharSequence?, description: CharSequence?): List<String> = listOfNotNull(text, description).map { it.toString().trim() }.filter { it.isNotEmpty() }
    }
}

/** The phone as the ask loop sees it. The implementation is the normal accessibility path with stricter rules. */
interface AskPhone {
    suspend fun snapshot(): ScreenSnapshot

    /**
     * False when nothing was done. With a [target] (a tap or typing) the live view must still be exactly that one, not
     * covered by another window, and only its own accessibility action is used: never a tap on coordinates.
     */
    suspend fun execute(action: Action, target: Target?): Boolean

    /** Moves exactly [area] by at most one page through its accessibility scroll action. [Scrolled.MOVED]: the view said so. */
    suspend fun scroll(area: Target, down: Boolean): Scrolled

    /** Is the screen of the latest [snapshot] protected from screenshots? */
    suspend fun protectedNow(): Boolean
    suspend fun pause(ms: Long)

    /** Asks the owner for a yes before a row is opened (SafetyPolicy said Confirm). */
    suspend fun confirm(row: String): Boolean

    /** Throws when the owner said STOP. */
    fun checkStop()
}

/** The app that this question itself put in front last (at first: the one that was there). Another one means that the owner took over. */
class Front(
    private val ignored: Set<String> = setOf(""),
    /** Until this question opens an app itself (a calendar read without its app never does), the owner may go on using the phone. */
    private val follows: Boolean = false,
) {
    @Volatile private var own: String? = null
    @Volatile private var placed = false

    /** [pkg] is in front now. [ignored]: no window for a moment, and Contralto's own ones. */
    fun check(pkg: String) { if (pkg in ignored) return; if (own == null || follows && !placed) own = pkg else if (pkg != own) throw SourceException(Trouble.SCREEN_CHANGED) }
    fun put(pkg: String) { own = pkg; placed = true }
}

/** [ReadGate.search] only wrote the text: the app's own button starts the search. */
internal const val SEARCH_TYPED = "typed, not sent"

/**
 * The only way a question touches the phone: everything is denied unless it is in this list, and the fixed [SafetyPolicy]
 * is asked as well. The decision depends on the action, the screen and what this gate did before, never on the model.
 *
 * Allowed: opening the one chosen app; typing into its search field; scrolling the list or the mail; Back from what this
 * gate opened. Calendar: the search control, and no entry. Mail: dated list rows and recognised search controls.
 * Nothing is pressed while a mail is open. While any other text field is visible (a draft, a quick reply) nothing is
 * done, not even Back.
 */
class ReadGate(
    private val phone: AskPhone,
    private val policy: SafetyPolicy,
    val packageName: String,
    private val calendar: Boolean,
    private val front: Front = Front(),
    /** Per app: the last term typed for a question (kept in memory only), to know a search that an earlier one left open. */
    private val left: MutableMap<String, String> = HashMap(),
    private val now: () -> LocalDateTime,
) {
    /** Numbers only, for the report and the metrics. */
    var confirmed = 0; private set
    var blocked = 0; private set
    val words = ArrayList<String>()

    /** The search now open was opened by this gate (with [term] in it), not left there by the owner or an earlier question. */
    private var ownSearch = false
    private var term: String? = null

    /** This gate opened a mail and has not left it: a long mail may show nothing that tells it is one. */
    private var mailOpen = false

    /** Mail: the field that the app's search button brought up, when its own words do not say that it is for the search. */
    private var ownField: String? = null

    /** Mail: steps into the app that Back can undo without leaving it. */
    private var depth = 0

    /** Views of this page that say they scrolled but did not move the text: not tried again for every screen of a mail. */
    private val still = HashSet<String>()

    /** Mails whose opening was agreed to: opening the same one again for its missing text is not asked twice. */
    private val agreed = HashSet<String>()

    /** A new page may be in front: it is checked for screenshot protection before it is used. */
    private var fresh = true

    private fun recognisedList(s: ScreenSnapshot): Boolean = AskScreens.agenda(s, now()).rows.isNotEmpty() || AskScreens.saysEmpty(s)

    /** Is a mail open on [s]? Nothing can be pressed there. */
    fun mailOpen(s: ScreenSnapshot): Boolean = !calendar && (mailOpen || AskScreens.mailShown(s))

    private fun key(n: UiNode) = "${n.resourceId} ${n.className} ${n.hintText}"

    private fun ownField(s: ScreenSnapshot): UiNode? = if (ownField == null || AskScreens.mailShown(s)) null else AskScreens.visible(s).filter { it.editable }.singleOrNull()?.takeIf { key(it) == ownField }

    /** A text field that is not the search is visible. */
    fun composing(s: ScreenSnapshot): Boolean = AskScreens.composing(s) && ownField(s) == null

    /** Why [action] is not on the list, or null when it is. Tested directly. */
    fun denied(action: Action, s: ScreenSnapshot): String? {
        if (action is Action.LaunchApp) return if (action.packageName == packageName) null else "another app"
        if (s.packageName != packageName) return "another app is in front"
        if (s.secure) return "secure screen"
        if (composing(s)) return COMPOSE
        return when (action) {
            is Action.ClickNode -> if (calendar) when {
                AskScreens.searchButton(s)?.id != action.nodeId -> "calendar entries are not opened"
                AskScreens.searchShown(s) && !ownSearch -> "a search that is not ours"
                else -> if (recognisedList(s)) null else NO_LIST
            } else {
                val n = s.nodes.firstOrNull { it.id == action.nodeId }
                val tree = ScreenTree(s)
                when {
                    n == null || n.editable && !AskScreens.isSearchBar(tree, n) -> "there is nothing to press"
                    mailOpen(s) -> MAIL_OPEN
                    else -> ScreenLines.never(s, tree, n) ?: when {
                        ScreenLines.isMailRow(s, tree, n) -> null
                        ownField(s) != null -> if (searchSubmit(s)?.id == n.id) null else ScreenLines.NOT_READING
                        AskScreens.searchButton(s)?.id == n.id -> null
                        else -> ScreenLines.NOT_READING
                    }
                }
            }
            is Action.TypeText -> {
                val f = AskScreens.searchField(s) ?: ownField(s)
                when {
                    // Enter could do anything in a field that only the way to it tells to be the search.
                    action.submit && f != null && f.id == ownField(s)?.id -> "not a field to send"
                    f == null || f.id != action.nodeId || mailOpen(s) -> "not the search field"
                    calendar && !ownSearch -> "a search field that is not ours"
                    AskScreens.typed(f).let { it.isNotEmpty() && it != term?.trim() && (calendar || it != left[packageName]?.trim()) } -> OTHER_TEXT
                    else -> null
                }
            }
            is Action.Scroll -> if (action.direction != Direction.UP && action.direction != Direction.DOWN) "only up and down" else if (AskScreens.mainArea(s) == null) NO_AREA else null
            Action.Back -> when {
                mailOpen(s) -> null
                AskScreens.searchShown(s) && !losesNothing(s) -> OTHER_TEXT
                depth > 0 || if (calendar) AskScreens.searchShown(s) else foreignSearch(s) -> null
                else -> LEAVES
            }
            else -> "not a reading action"
        }
    }

    /** A search with words in it that was there before this question. An empty field may simply be part of the app's list. */
    private fun foreignSearch(s: ScreenSnapshot): Boolean = AskScreens.searchShown(s) && AskScreens.searchField(s)?.let { AskScreens.typed(it).isNotEmpty() } != false

    /** Leaving this search drops no text that somebody may still be typing: it is empty, ours, or the results are already there. */
    private fun losesNothing(s: ScreenSnapshot): Boolean {
        val text = AskScreens.searchField(s)?.let { AskScreens.typed(it) } ?: return true // a bar over the results of a search that was sent
        if (text.isEmpty() || ownSearch || text == left[packageName]?.trim() || AskScreens.saysEmpty(s)) return true
        val rows = AskText.norm(if (calendar) AskScreens.events(s, now()).joinToString(" ") { "${it.title} ${it.place}" } else ScreenLines.of(s).filter { it.kind == ScreenLine.Kind.ROW }.joinToString(" ") { it.text })
        return (AskText.words(text) + AskText.norm(text)).any { it.isNotEmpty() && it in rows }
    }

    private fun refuse(why: String, s: ScreenSnapshot): Nothing = throw SourceException(
        when {
            s.secure -> Trouble.SECURE
            why == COMPOSE -> Trouble.COMPOSING
            why == OTHER_TEXT -> Trouble.SEARCH_IN_USE
            s.packageName != packageName -> Trouble.SCREEN_CHANGED
            else -> Trouble.NOT_UNDERSTOOD
        },
    )

    /** [action] with the view it is meant for, or without one (launch, Back). */
    private suspend fun act(action: Action, s: ScreenSnapshot): Boolean {
        val id = (action as? Action.ClickNode)?.nodeId ?: (action as? Action.TypeText)?.nodeId
        fresh = true
        still.clear()
        return phone.execute(action, id?.let { i -> Target.of(s, s.nodes.first { it.id == i }) })
    }

    /** Runs [action] on screen [s] (the latest snapshot) or throws. [row]: the mail a tap opens; [opened] is called at that tap. */
    private suspend fun run(action: Action, s: ScreenSnapshot, row: ScreenLine? = null, opened: () -> Unit = {}): Boolean {
        phone.checkStop()
        denied(action, s)?.let { refuse(it, s) }
        var act = action
        var on = s
        when (val v = policy.check(action, s)) {
            Verdict.Allow -> {}
            is Verdict.Confirm -> {
                // Only opening a mail is worth a question; a search control that needs one is not used.
                if (row == null) throw SourceException(Trouble.NOT_UNDERSTOOD)
                val word = word(v.reason)
                if (row.text !in agreed) {
                    confirmed++
                    words += word
                    if (!phone.confirm(row.text)) throw SourceException(Trouble.ROW_DECLINED, word)
                    agreed += row.text
                }
                // The question may have taken a while: the row must still be where it was.
                on = look()
                val same = ScreenLines.of(on).singleOrNull { it.kind == row.kind && it.parts == row.parts } ?: throw SourceException(Trouble.SCREEN_CHANGED)
                act = Action.ClickNode(same.id)
                denied(act, on)?.let { refuse(it, on) }
                when (val after = policy.check(act, on)) {
                    Verdict.Allow -> {}
                    is Verdict.Confirm -> if (after.reason != v.reason) throw SourceException(Trouble.SCREEN_CHANGED)
                    is Verdict.Block -> throw SourceException(Trouble.ROW_BLOCKED, word(after.reason))
                }
            }
            is Verdict.Block -> {
                if (row == null) throw SourceException(Trouble.NOT_UNDERSTOOD)
                blocked++
                val word = word(v.reason)
                words += word
                throw SourceException(Trouble.ROW_BLOCKED, word)
            }
        }
        if (row == null) return act(act, on)
        // Interrupted in the middle of a tap: it may have opened the mail.
        val done = try { act(act, on) } catch (e: Throwable) { opened(); throw e }
        if (done) { mailOpen = true; opened() }
        return done
    }

    private fun word(reason: String) = reason.substringAfter('\'', "").substringBeforeLast('\'')

    private suspend fun peek(): ScreenSnapshot {
        phone.checkStop()
        val s = phone.snapshot()
        if (s.packageName != packageName) throw SourceException(Trouble.SCREEN_CHANGED)
        if (s.secure) throw SourceException(Trouble.SECURE)
        return s
    }

    /** The protection belongs to the screen read last, so the probe always follows a snapshot. */
    private suspend fun checked(s: ScreenSnapshot): ScreenSnapshot {
        if (fresh) {
            if (phone.protectedNow()) throw SourceException(Trouble.SECURE)
            fresh = false
        }
        return s
    }

    /** The latest screen; another app in front or a protected screen ends the reading. */
    suspend fun look(): ScreenSnapshot = checked(peek())

    /** Opens the app and waits for it. */
    suspend fun open() {
        phone.checkStop()
        var s = phone.snapshot()
        if (s.packageName.isEmpty()) { phone.pause(POLL_MS); s = phone.snapshot() } // between two windows
        front.check(s.packageName)
        if (s.packageName == packageName) return
        if (!run(Action.LaunchApp(packageName), s)) throw SourceException(Trouble.NO_APP)
        front.put(packageName)
        repeat(POLLS) {
            phone.pause(POLL_MS)
            phone.checkStop()
            if (phone.snapshot().packageName == packageName) return
        }
        throw SourceException(Trouble.NOT_UNDERSTOOD)
    }

    /** Waits until [ready] and the screen stands still; the last screen otherwise. */
    suspend fun settled(polls: Int = POLLS, ready: (ScreenSnapshot) -> Boolean): ScreenSnapshot {
        var last: String? = null
        var s = peek()
        repeat(polls) {
            val sig = signature(s)
            if (ready(s) && sig == last) return checked(s)
            last = sig
            phone.pause(POLL_MS)
            s = peek()
        }
        return checked(s)
    }

    /** Calendar: types [text] into the app's search and submits it. False when the app shows no search that is understood. */
    suspend fun search(text: String): Boolean {
        var s = look()
        if (AskScreens.searchField(s) == null) {
            val button = AskScreens.searchButton(s) ?: return false
            if (denied(Action.ClickNode(button.id), s) == NO_LIST) return false
            if (!run(Action.ClickNode(button.id), s)) return false
            if (!ownSearch) term = null
            ownSearch = true
            s = settled(6) { AskScreens.searchField(it) != null }
        }
        val field = AskScreens.searchField(s) ?: return false
        return type(field.id, text, s)
    }

    private suspend fun type(field: Int, text: String, s: ScreenSnapshot): Boolean =
        run(Action.TypeText(field, text, submit = true), s).also { if (it) { term = text; left[packageName] = text } }

    // ---- mail: what the model asks for. Null = done; else why not, for the model. Throws when the reading must end.

    private fun softly(action: Action, s: ScreenSnapshot): String? = denied(action, s)?.also { if (it == COMPOSE || it == OTHER_TEXT || s.secure || s.packageName != packageName) refuse(it, s) }

    /** Presses [line]. [opened] is called when a row was pressed: it may be a mail, now marked as read. */
    suspend fun press(line: ScreenLine, s: ScreenSnapshot, opened: () -> Unit): String? {
        val a = Action.ClickNode(line.id)
        softly(a, s)?.let { return it }
        if (!run(a, s, line.takeIf { it.kind == ScreenLine.Kind.ROW }, opened)) return NOT_DONE
        depth++
        return null
    }

    /** Searches with [line], the search field or what opens it. [SEARCH_TYPED]: the text stands there and the app's own button starts the search. */
    suspend fun search(line: ScreenLine, text: String, s: ScreenSnapshot): String? {
        var on = s
        if (line.kind != ScreenLine.Kind.FIELD) {
            if (line.kind == ScreenLine.Kind.ROW || !AskScreens.namesSearch(line.text)) return NO_SEARCH
            press(line, s) {}?.let { return it }
            on = settled(16) { AskScreens.searchField(it) != null || AskScreens.onlyField(it) != null }
            if (AskScreens.searchField(on) == null && AskScreens.namesSearch(line.text)) ownField = AskScreens.onlyField(on)?.let(::key)
        }
        ownField(on)?.takeIf { line.kind != ScreenLine.Kind.FIELD || it.id == line.id }?.let { f ->
            val a = Action.TypeText(f.id, text, submit = false)
            softly(a, on)?.let { return it }
            if (!run(a, on)) return NOT_DONE
            term = text
            on = after(on)
            val go = searchSubmit(on)
            return if (go != null && press(go, on) {} == null) null else SEARCH_TYPED
        }
        val field = AskScreens.searchField(on) ?: return "no search field came up"
        if (line.kind == ScreenLine.Kind.FIELD && field.id != line.id) return "that is not the search field"
        softly(Action.TypeText(field.id, text, submit = true), on)?.let { return it }
        if (!type(field.id, text, on)) return NOT_DONE
        if (line.kind == ScreenLine.Kind.FIELD) depth++
        return null
    }

    /** Only the unique submit button of the search field just filled by this gate. */
    private fun searchSubmit(s: ScreenSnapshot): ScreenLine? {
        val field = ownField(s) ?: return null
        if (term.isNullOrBlank() || AskScreens.typed(field) != term) return null
        return ScreenLines.of(s).singleOrNull { it.kind == ScreenLine.Kind.BUTTON && START.matches(it.text.trim()) }
    }

    /** The way to the search on [s], or on the list before it (results often have none of their own); null when there is none. */
    suspend fun toSearch(s: ScreenSnapshot): Pair<ScreenSnapshot, ScreenLine>? {
        var on = s
        for (i in 0..2) {
            val lines = ScreenLines.of(on)
            lines.firstOrNull { it.id == AskScreens.searchField(on)?.id || it.kind == ScreenLine.Kind.BUTTON && AskScreens.namesSearch(it.text) }?.let { return on to it }
            if (denied(Action.Back, on) != null) return null
            back(on)
            on = after(on)
        }
        return null
    }

    suspend fun leave(s: ScreenSnapshot): String? {
        softly(Action.Back, s)?.let { return it }
        back(s)
        return null
    }

    /** The screen after an action on [before], once it stands still and its text is there; [ready] waits for more, up to [polls] looks. */
    suspend fun after(before: ScreenSnapshot?, polls: Int = POLLS + 8, ready: (ScreenSnapshot) -> Boolean = { true }): ScreenSnapshot {
        val old = before?.let { signature(it) }
        var last = ""
        var still = 0
        var s = peek()
        for (i in 0 until polls) {
            val sig = signature(s)
            still = if (sig == last) still + 1 else 0
            last = sig
            if (still >= STILL && sig.isNotEmpty() && (sig != old || i >= UNCHANGED) && !AskScreens.loading(s) && ready(s)) break
            phone.pause(POLL_MS)
            s = peek()
        }
        // What a pressed row led to is an opened mail unless it is plainly a list again (a folder, a search suggestion).
        if (mailOpen && !AskScreens.mailShown(s) && ScreenLines.of(s).count { it.kind == ScreenLine.Kind.ROW } >= LIST_ROWS) mailOpen = false
        return checked(s)
    }

    /**
     * One page on. The scrollable views around the text are tried innermost first, and what counts is that the text
     * moved, not what the view says: a web view inside a scroll view reports success and stays. [Scrolled.FAILED] when
     * none moved it although one was not certainly at its end.
     */
    suspend fun scroll(s: ScreenSnapshot, down: Boolean = true): Scrolled {
        phone.checkStop()
        val a = Action.Scroll(if (down) Direction.DOWN else Direction.UP)
        denied(a, s)?.let { if (it == NO_AREA) return Scrolled.END else refuse(it, s) }
        if (policy.check(a, s) != Verdict.Allow) return Scrolled.FAILED
        var on = s
        var failed = false
        val tried = HashSet<String>()
        while (true) {
            val areas = AskScreens.scrollAreas(on, down)
            val keys = areas.mapIndexed { i, n -> "${areas.size - i} ${n.className} ${n.resourceId}" }
            val i = keys.indices.firstOrNull { keys[it] !in tried && keys[it] !in still } ?: break
            tried += keys[i]
            when (phone.scroll(Target.of(on, areas[i]), down)) {
                Scrolled.END -> {}
                Scrolled.FAILED -> { failed = true; on = look() }
                Scrolled.MOVED -> {
                    val before = on
                    on = settled(6) { AskScreens.moved(before, it) }
                    if (AskScreens.moved(before, on)) return Scrolled.MOVED
                    failed = true
                    still += keys[i]
                }
            }
        }
        return if (failed || AskScreens.webGoesOn(on, down)) Scrolled.FAILED else Scrolled.END
    }

    suspend fun back(s: ScreenSnapshot) {
        val fromMail = mailOpen(s)
        if (!run(Action.Back, s)) return
        mailOpen = false
        if (depth > 0) depth--
        if (!fromMail) { ownSearch = false; ownField = null; term = null }
    }

    private fun signature(s: ScreenSnapshot) = AskScreens.visible(s).joinToString("|") { AskScreens.label(it) + it.bounds.top }

    private companion object {
        const val POLL_MS = 250L
        const val POLLS = 24
        const val COMPOSE = "compose screen"
        const val OTHER_TEXT = "the search field holds other text"
        const val NO_LIST = "no recognised list"
        const val NO_AREA = "nothing to scroll"
        const val MAIL_OPEN = "on an opened mail you can only scroll, go back or answer"
        const val LEAVES = "Back would leave the app"
        const val NOT_DONE = "it could not be pressed"
        const val NO_SEARCH = "that is not the search"
        val START = Regex("OK|検索(?:する)?|search|搜索|确定", RegexOption.IGNORE_CASE)
        /** Equal looks in a row (about 0.27 s each) that make a screen stand still. */
        const val STILL = 3
        /** Looks after which an action that changed nothing is taken as one. */
        const val UNCHANGED = 10
        const val LIST_ROWS = 3
    }
}
