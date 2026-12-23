package dev.contralto.app

import android.content.Context
import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.ask.AskApps
import dev.contralto.core.ask.AskEnd
import dev.contralto.core.ask.AskLoop
import dev.contralto.core.ask.AskModel
import dev.contralto.core.ask.AskPhone
import dev.contralto.core.ask.AskResult
import dev.contralto.core.ask.AskKind
import dev.contralto.core.ask.AskRoute
import dev.contralto.core.ask.AskRouter
import dev.contralto.core.ask.AskSorter
import dev.contralto.core.ask.CalendarEntries
import dev.contralto.core.ask.ChoiceModel
import dev.contralto.core.ask.DirectCalendarSource
import dev.contralto.core.ask.AskSpeech
import dev.contralto.core.ask.Front
import dev.contralto.core.ask.MailByScreen
import dev.contralto.core.ask.ReadGate
import dev.contralto.core.ask.ScreenCalendarSource
import dev.contralto.core.ask.Scrolled
import dev.contralto.core.ask.Target
import dev.contralto.core.ask.WatchedModel
import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.CrossApp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Settings of the questions about mail and calendar (SharedPreferences). Off by default; not part of the settings transfer. */
class AskSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("ask", Context.MODE_PRIVATE)
    var enabled: Boolean
        get() = prefs.getBoolean("enabled", false)
        set(v) = prefs.edit().putBoolean("enabled", v).apply()
    /** Questions that do not name the mail or the calendar (「眼科って何日？」): ask the AI server whether they are about them. On with
     *  [enabled]: 1 of 40 other questions was taken for one of these in the first run on a frozen set (2026-12-20). */
    var sortsQuestions: Boolean
        get() = prefs.getBoolean("sortsQuestions", true)
        set(v) = prefs.edit().putBoolean("sortsQuestions", v).apply()
    /** Package of the mail app to read; null = the only known one that is installed. */
    var mailApp: String?
        get() = prefs.getString("mailApp", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("mailApp", v?.trim()).apply()
    var calendarApp: String?
        get() = prefs.getString("calendarApp", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("calendarApp", v?.trim()).apply()
    /** With the calendar permission: the account whose calendars are read; null = all. Never logged (a mail address). */
    var calendarAccount: String?
        get() = prefs.getString("calendarAccount", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("calendarAccount", v?.trim()).apply()
}

/** What the orchestrator lends for one command: its executor, its confirmation channel and its stop flag. */
interface AskAccess {
    suspend fun snapshot(): ScreenSnapshot
    suspend fun execute(action: Action): Boolean
    /** A tap or typing on exactly the view that was read, or nothing (false); see [StrictNodes]. */
    suspend fun exact(action: Action, target: Target): Boolean
    suspend fun exactScroll(area: Target, down: Boolean): Scrolled
    /** Protection of the screen of the latest [snapshot]. Android tells FLAG_SECURE only in answer to a screenshot request; the picture is dropped unread. */
    suspend fun probeSecure(): Boolean
    suspend fun confirm(question: String): Boolean
    fun checkStop()
    /** Said and shown: fixed sentences only, never mail text. */
    fun progress(text: String)
}

/** Takes a command only when it is a question about mail or calendar content; null in the orchestrator = not built in. */
interface AskHook {
    fun takes(command: String, lang: Lang): Boolean

    /** A question that names neither: worth one [isOwn] call when nothing before the brain has answered it. No model is asked here. */
    fun mayTake(command: String, lang: Lang): Boolean = false

    /** The model's view of a [mayTake] question: is it about the owner's own mail or calendar? */
    suspend fun isOwn(command: String): Boolean = false

    /** [sure] false: after [isOwn]; a result with passOn then hands the command back. */
    suspend fun answer(command: String, lang: Lang, access: AskAccess, sure: Boolean = true): AskResult
}

/**
 * Wires the read-only loop (core, dev.contralto.core.ask) to the phone. [model] is null when the owner has no remote AI
 * server (the on-device model is never used: it cannot do this, and mail must not go anywhere unexpected).
 */
class MailCalendarAsk(
    private val enabled: () -> Boolean,
    private val mailApp: () -> String?,
    private val calendarApp: () -> String?,
    private val apps: () -> List<AppEntry>,
    private val policy: SafetyPolicy,
    private val model: () -> AskModel?,
    private val askOwner: suspend (String) -> String?,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val home: () -> ZoneId = ZoneId::systemDefault,
    /** Contralto's own windows are not "another app in front". */
    private val ownPackage: String = "",
    private val sorts: () -> Boolean = { false },
    /** Reads the calendar without its app; null while the owner has not given the permission (then its screen is read). */
    private val calendarStore: () -> (suspend (LocalDate, LocalDate) -> CalendarEntries?)? = { null },
) : AskHook {
    /** Search terms the last questions left in the apps: in memory only, to tell them from what the owner types. */
    private val left = java.util.concurrent.ConcurrentHashMap<String, String>()

    override fun takes(command: String, lang: Lang): Boolean = enabled() && route(command, lang) == AskRoute.YES

    override fun mayTake(command: String, lang: Lang): Boolean = enabled() && sorts() && route(command, lang) == AskRoute.MAYBE && model() is ChoiceModel

    override suspend fun isOwn(command: String): Boolean = (model() as? ChoiceModel)?.let { AskSorter.sort(it, command) } == AskKind.OWN

    private fun route(command: String, lang: Lang): AskRoute {
        val own = (AskApps.MAIL + AskApps.CALENDAR + listOfNotNull(mailApp(), calendarApp())).toSet()
        val others = CrossApp.mentions(command, apps(), lang).any { named -> named.none { it in own } }
        return AskRouter.route(command, others)
    }

    override suspend fun answer(command: String, lang: Lang, access: AskAccess, sure: Boolean): AskResult {
        val today = now()
        val say = AskSpeech.of(lang, today.toLocalDate(), home())
        fun end(text: String, e: AskEnd) = AskResult(text, e, 0, 0, 0, emptyList(), passOn = !sure)
        val server = model() ?: return end(say.needsServer, AskEnd.TROUBLE)
        val installed = apps().map { it.packageName }
        val mail = AskApps.pick(mailApp(), installed, AskApps.MAIL)
        val calendar = AskApps.pick(calendarApp(), installed, AskApps.CALENDAR)
        val store = calendarStore()
        if (mail == null && calendar == null && store == null) return end(say.noApp, AskEnd.TROUBLE)
        access.progress(say.start)
        val phone = Phone(access, say)
        // The screen is looked at while the server thinks: STOP or another app in front drops the request at once.
        val front = Front(setOf("", ownPackage), follows = store != null)
        suspend fun guard() { access.checkStop(); front.check(access.snapshot().packageName) }
        val watched = WatchedModel(server) { guard() }
        val loop = AskLoop(
            watched,
            mail?.let { MailByScreen(watched, ReadGate(phone, policy, it, false, front, left, now), lang, today, home(), access::checkStop, sure) },
            store?.let { DirectCalendarSource(home(), when (lang) { Lang.JA -> "終日"; Lang.ZH -> "全天"; else -> "all day" }, it) }
                ?: calendar?.let { ScreenCalendarSource(ReadGate(phone, policy, it, true, front, left, now), now) },
            lang, today,
            askOwner = { q -> phone.talking = true; try { askOwner(q) } finally { phone.talking = false }.also { guard() } },
            checkStop = access::checkStop,
            home = home(),
            sure = sure,
        )
        return coroutineScope {
            val still = launch { while (true) { delay(STILL_MS); if (!phone.talking) access.progress(say.stillWorking) } }
            try {
                withTimeoutOrNull(MAX_MS) { loop.run(command) } ?: loop.cutOff(say.gaveUp, AskEnd.GAVE_UP)
            } finally { still.cancel() }
        }
    }

    private class Phone(private val access: AskAccess, private val say: AskSpeech) : AskPhone {
        @Volatile var talking = false
        override suspend fun snapshot(): ScreenSnapshot = access.snapshot()
        override suspend fun execute(action: Action, target: Target?): Boolean = if (target == null) access.execute(action) else access.exact(action, target)
        override suspend fun scroll(area: Target, down: Boolean): Scrolled = access.exactScroll(area, down)
        override suspend fun protectedNow(): Boolean = access.probeSecure()
        override suspend fun pause(ms: Long) = delay(ms)
        override suspend fun confirm(row: String): Boolean { talking = true; return try { access.confirm(say.mayOpen(row)) } finally { talking = false } }
        override fun checkStop() = access.checkStop()
    }

    private companion object {
        const val STILL_MS = 20_000L
        /** Below the orchestrator's watchdog (180 s without a finished stage). */
        const val MAX_MS = 150_000L
    }
}
