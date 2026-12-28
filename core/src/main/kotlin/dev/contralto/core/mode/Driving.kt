package dev.contralto.core.mode

import dev.contralto.core.Action
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.ModeMessages
import dev.contralto.core.rules.phrases.NavPhrases

/**
 * Driving with Google Maps navigation in one of 2–3 panes, by voice, eyes-free (design.md「運転中（Google マップのナビ）」).
 * Pure parts: what a command asks, read-only answers from the Maps pane's nodes, the confirmation before a final
 * state-changing tap, and the driving-mode limits.
 */
object Driving {
    const val MAPS = "com.google.android.apps.maps"

    sealed interface Nav {
        val readOnly: Boolean get() = false
        data object Eta : Nav { override val readOnly get() = true }
        data object NextTurn : Nav { override val readOnly get() = true }
        data object Distance : Nav { override val readOnly get() = true }
        data object Route : Nav { override val readOnly get() = true }
        data class SetDestination(val place: String) : Nav
        data class AddStop(val place: String) : Nav
        data object AvoidTolls : Nav
        data object StartNavigation : Nav
        data object StopNavigation : Nav
    }

    /** Null: not about navigation. [lang]: the command's language (its phrase table, [NavPhrases]). [navigating]: guidance is on or Maps is in front; asked only for words that can mean something else. */
    fun parse(command: String, lang: Lang = Lang.JA, navigating: () -> Boolean = { true }): Nav? {
        val t = NavPhrases.of(lang)
        val c = t.clean(command)
        return when {
            t.stopNavigation.containsMatchIn(c) -> Nav.StopNavigation
            t.avoidWhat.containsMatchIn(c) && t.avoidVerb.containsMatchIn(c) -> Nav.AvoidTolls
            t.addStop.firstNotNullOfOrNull { it.find(c) } != null -> Nav.AddStop(t.addStop.firstNotNullOf { it.find(c) }.groupValues[1])
            t.startNavigation.containsMatchIn(c) -> Nav.StartNavigation
            t.eta.containsMatchIn(c) || (t.etaWhileNavigating.containsMatchIn(c) && navigating()) -> Nav.Eta
            t.nextTurn.containsMatchIn(c) -> Nav.NextTurn
            t.distance.containsMatchIn(c) || (t.distanceWhileNavigating.containsMatchIn(c) && navigating()) -> Nav.Distance
            t.route.containsMatchIn(c) -> Nav.Route
            t.destinationLead(c) -> t.destination.find(c)?.groupValues?.get(1)?.takeIf { it.length in 1..30 }
                ?.let { Nav.SetDestination(t.place(it)) }
            t.goTo.firstNotNullOfOrNull { it.find(c)?.groupValues?.get(1) }
                ?.takeIf { it.length in 1..30 } != null ->
                Nav.SetDestination(t.goTo.firstNotNullOf { it.find(c)?.groupValues?.get(1) })
            t.destination.find(c)?.let { it.groupValues[1].length in 1..30 && t.destinationHint.containsMatchIn(c) } == true ->
                Nav.SetDestination(t.place(t.destination.find(c)!!.groupValues[1]))
            else -> null
        }
    }

    /**
     * The question before starting / changing navigation to [place] by intent (google.navigation:q=…): start when not
     * navigating, change of destination while navigating.
     */
    fun destinationQuestion(place: String, navigating: Boolean, lang: Lang = Lang.JA): String {
        val m = ModeMessages.of(lang)
        return if (navigating) m.changeDestQuestion(place) else m.startNavQuestion(place)
    }

    private val NAV_SERVICE = Regex("""ServiceRecord\{[^\}]*com\.google\.android\.apps\.maps/[\w.]*navcore[\w.]*NavigationService[^\n]*\n(?:[^\n]*\n){0,3}?\s*isForeground=true""")

    /**
     * `dumpsys activity services com.google.android.apps.maps` → Maps' navigation service runs in the foreground (it
     * does while guidance is on, even when Maps shows its search screen and no turn / minutes are on screen).
     */
    fun navigationServiceRunning(dump: String): Boolean = NAV_SERVICE.containsMatchIn(dump)

    /** One tier-0 step of 「ナビを終了して」 (after the up-front 「はい」). */
    sealed interface EndStep {
        val nodeId: Int
        /** The navigation screen's exit control. */
        data class Exit(override val nodeId: Int) : EndStep
        /** Maps shows its search over the navigation: its up / close control first (never Back: 1 activity). */
        data class CloseSearch(override val nodeId: Int) : EndStep
    }

    private val EXIT_LABEL = Regex("^(?:ナビを?)?(?:終了|案内を終了)$|ナビ(?:ゲーション)?を終了|^(?:Exit|Close|End) navigation$|^Exit$", RegexOption.IGNORE_CASE)
    private val EXIT_ID = Regex("(?:close|exit|end)_?navigation|footer_close|nav_exit", RegexOption.IGNORE_CASE)
    private val CLOSE_LABEL = Regex("^(?:戻る|閉じる|上へ移動|検索を閉じる|クリア|Navigate up|Back|Close|Close search)$", RegexOption.IGNORE_CASE)
    private val SEARCH_ID = Regex("search_omnibox|search_box|omnibox", RegexOption.IGNORE_CASE)

    /**
     * The next node to click to end navigation from Maps' [nodes]: the exit control when visible, else the search UI's
     * up / close control when a search field is shown, else null (nothing safe to press).
     */
    fun endStep(nodes: List<UiNode>): EndStep? {
        val ok = nodes.filter { it.enabled && it.bounds.width > 0 && it.bounds.height > 0 }
        ok.firstOrNull { EXIT_LABEL.containsMatchIn(label(it)) || (it.resourceId?.let { r -> EXIT_ID.containsMatchIn(r) } == true) }
            ?.let { return EndStep.Exit(it.id) }
        val searching = ok.any { it.editable || it.resourceId?.let { r -> SEARCH_ID.containsMatchIn(r) } == true }
        if (!searching) return null
        return ok.filter { CLOSE_LABEL.matches(label(it)) }.minByOrNull { it.bounds.top }?.let { EndStep.CloseSearch(it.id) }
    }

    /** google.navigation `avoid=` letters for 「有料道路／高速／フェリーを避けて」: t (tolls), h (highways), f (ferries). */
    fun avoidCodes(command: String, lang: Lang = Lang.JA): String {
        val t = NavPhrases.of(lang)
        return buildString {
            if (t.tolls.containsMatchIn(command)) append('t')
            if (t.highways.containsMatchIn(command)) append('h')
            if (t.ferries.containsMatchIn(command)) append('f')
        }.ifEmpty { "t" }
    }

    fun avoidQuestion(codes: String, lang: Lang = Lang.JA): String = ModeMessages.of(lang).avoidQuestion(codes)

    /** The question asked before the final tap of a state-changing request (「はい」 to go on). */
    fun confirmQuestion(n: Nav, lang: Lang = Lang.JA): String? {
        val m = ModeMessages.of(lang)
        return when (n) {
            is Nav.SetDestination -> m.changeDestQuestion(n.place)
            is Nav.AddStop -> m.addStopQuestion(n.place)
            Nav.AvoidTolls -> m.avoidQuestion("t")
            Nav.StartNavigation -> m.startNavigationQuestion
            Nav.StopNavigation -> m.stopNavigationQuestion
            else -> null
        }
    }

    private fun label(n: UiNode) = listOfNotNull(n.text, n.contentDescription).joinToString(" ").trim()

    private val MINUTES = Regex("""(\d+)\s*時間\s*(\d+)\s*分|(\d+)\s*分""")
    private val ARRIVAL = Regex("""(\d{1,2}:\d{2})\s*(?:到着|着)|(?:到着|着)\s*(?:予定)?\s*(\d{1,2}:\d{2})""")
    private val KM = Regex("""(\d+(?:\.\d+)?)\s*(km|キロ|m|メートル)\b""")
    private val TURN = Regex("右折|左折|直進|Uターン|斜め右|斜め左|方面|合流|出口|右方向|左方向|ラウンドアバウト")

    /**
     * A read-only answer from the Maps pane's nodes (no touching). Null: not readable there (Contralto then says so; it does
     * not go looking while driving).
     */
    fun answer(n: Nav, nodes: List<UiNode>, lang: Lang = Lang.JA): String? {
        val m = ModeMessages.of(lang)
        val visible = nodes.filter { it.visibleToUser }
        val labels = visible.map { label(it) }.filter { it.isNotEmpty() }
        val all = labels.joinToString(" / ")
        return when (n) {
            Nav.Eta -> {
                val arrival = ARRIVAL.find(all)?.let { it.groupValues[1].ifEmpty { it.groupValues[2] } }
                val mins = MINUTES.find(all)?.value?.replace(" ", "")
                when {
                    arrival != null && mins != null -> m.etaFull(mins, arrival)
                    arrival != null -> m.etaArrival(arrival)
                    mins != null -> m.etaMinutes(mins)
                    else -> null
                }
            }
            Nav.Distance -> {
                // The remaining distance sits with the ETA (bottom sheet); the turn banner's distance is the next turn's.
                val withEta = labels.firstOrNull { MINUTES.containsMatchIn(it) && KM.containsMatchIn(it) }
                (withEta?.let { KM.find(it) } ?: KM.findAll(all).lastOrNull())?.let { m.remaining(it.value.replace(" ", "")) }
            }
            Nav.NextTurn -> {
                // The guidance banner is the top-most text naming a manoeuvre.
                val banner = visible.filter { TURN.containsMatchIn(label(it)) }.minByOrNull { it.bounds.top } ?: return null
                val near = visible.filter { KM.containsMatchIn(label(it)) && kotlin.math.abs(it.bounds.top - banner.bounds.top) < 400 }
                    .minByOrNull { kotlin.math.abs(it.bounds.top - banner.bounds.top) }
                val dist = near?.let { KM.find(label(it))?.value?.replace(" ", "") }
                m.nextTurn(dist, label(banner))
            }
            Nav.Route -> labels.firstOrNull { it.contains("経由") }?.let { m.route(it) }
            else -> null
        }
    }

    /** Maps is navigating (turn banner + ETA on screen). Used for automatic driving mode. */
    fun isNavigating(s: ScreenSnapshot): Boolean = s.packageName == MAPS && isNavigatingLabels(s.nodes.map { label(it) })

    /** Texts of the Maps window: a manoeuvre banner and a minutes figure. */
    fun isNavigatingLabels(labels: List<String>): Boolean =
        labels.any { TURN.containsMatchIn(it) } && labels.any { MINUTES.containsMatchIn(it) }

    private val FINAL = Regex("^(?:ナビを?)?(?:終了|案内を終了|Exit|開始|スタート|ナビ開始|経由地を追加|追加|目的地(?:に設定|を変更)|ルートを変更|有料道路を使わない|有料道路を回避|適用|完了|完了しました)$", RegexOption.IGNORE_CASE)

    /**
     * Never ends navigation or changes the route without the owner's 「はい」: a tap on a Maps control that commits a
     * change asks [confirmQuestion] for the running command (or a generic question).
     */
    /**
     * [preconfirmed]: the owner already said 「はい」 to this command's question before Contralto touched anything (state-changing
     * navigation commands are confirmed up front); the final tap is then not asked again.
     */
    class NavigationGuard(
        private val inner: SafetyPolicy, private val preconfirmed: () -> Boolean = { false },
        /** The running command's language: the question is asked in it. */
        private val lang: () -> Lang = { Lang.JA },
        private val command: () -> String?,
    ) : SafetyPolicy {
        override fun check(action: Action, screen: ScreenSnapshot): Verdict {
            val v = inner.check(action, screen)
            if (v !is Verdict.Allow || screen.packageName != MAPS || preconfirmed()) return v
            val node = when (action) {
                is Action.ClickNode -> screen.nodes.firstOrNull { it.id == action.nodeId }
                is Action.Tap -> screen.nodes.filter {
                    action.x >= it.bounds.left && action.x < it.bounds.right && action.y >= it.bounds.top && action.y < it.bounds.bottom
                }.minByOrNull { it.bounds.width.toLong() * it.bounds.height }
                else -> null
            } ?: return v
            val l = label(node)
            if (!FINAL.matches(l)) return v
            val lg = lang()
            val m = ModeMessages.of(lg)
            val q = command()?.let { parse(it, lg) }?.let { confirmQuestion(it, lg) }
                ?: if (Regex("終了|Exit", RegexOption.IGNORE_CASE).containsMatchIn(l)) m.stopNavigationQuestion else m.pressQuestion(l)
            return Verdict.Confirm(q)
        }
    }

    /**
     * Driving mode: nothing outside the Maps pane except read-only answers (no taps, typing, launches, Back/Home
     * elsewhere). Inside Maps the other rules (confirmation) still apply.
     */
    class DrivingLimits(
        private val inner: SafetyPolicy, private val lang: () -> Lang = { Lang.JA }, private val active: () -> Boolean,
    ) : SafetyPolicy {
        override fun check(action: Action, screen: ScreenSnapshot): Verdict {
            if (!active()) return inner.check(action, screen)
            val onlyNav = ModeMessages.of(lang()).drivingOnlyNav
            val passive = action is Action.Answer || action is Action.Done || action is Action.Refuse
            if (!passive && screen.packageName != MAPS) return Verdict.Block(onlyNav)
            if (action is Action.LaunchApp && action.packageName != MAPS) return Verdict.Block(onlyNav)
            if (action is Action.OpenUrl || action is Action.Home) return Verdict.Block(onlyNav)
            return inner.check(action, screen)
        }
    }

    /** Driving-mode setting: off / auto (while Maps navigates) / on. */
    enum class Mode { OFF, AUTO, ON;
        companion object { fun parse(s: String?): Mode? = entries.firstOrNull { it.name.equals(s?.trim(), true) } }
    }

    fun active(mode: Mode, navigating: Boolean): Boolean = mode == Mode.ON || (mode == Mode.AUTO && navigating)
}
