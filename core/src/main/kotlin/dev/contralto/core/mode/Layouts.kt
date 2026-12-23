package dev.contralto.core.mode

import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.rules.AppAliases
import dev.contralto.core.rules.CrossApp
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.ModeMessages
import dev.contralto.core.rules.phrases.LayoutPhrases

/**
 * Contralto builds multi-window layouts when the owner asks (「マップとSpotifyを2画面で開いて」「左にマップ、右にYouTube」
 * 「上下で」「3画面で…」「〇〇をポップアップで開いて」「2画面をやめて」). Pure parts: the request, layout reading and the
 * result check. Execution: app LayoutBuilder (WMShell split-screen commands through Shizuku).
 */
object Layouts {
    enum class Arrangement { ANY, SIDE_BY_SIDE, STACKED }

    sealed interface Request {
        /** [apps] in position order: first = left / top. */
        data class Split(val apps: List<String>, val arrangement: Arrangement) : Request
        data class Popup(val app: String) : Request
        /** Leave split screen (only on request); [keep]: the named app to keep in front. */
        data class Exit(val keep: String?) : Request
        /** Looked like a layout command but an app name was not recognised. */
        data class Unknown(val name: String) : Request
    }

    /**
     * The app [segment] names: a launcher label / alias ([CrossApp]), else a system app by its usual name (「設定」
     * "Settings" 「设置」 is com.android.settings even when no launcher entry is labelled so, [AppAliases.systemApp]).
     */
    private fun app(segment: String, apps: List<AppEntry>, lang: Lang): String? =
        CrossApp.mentions(segment, apps, lang).firstOrNull()?.firstOrNull() ?: AppAliases.systemApp(segment.trim(), apps)

    /** The apps of 「AとB」 "A and B" 「A和B」, each part resolved on its own; [Request.Unknown] names the first unknown part. */
    private fun list(segment: String, apps: List<AppEntry>, p: LayoutPhrases, lang: Lang): Pair<List<String>?, String?> {
        val parts = segment.split(p.separator).map { it.trim() }.filter { it.isNotEmpty() }
        val out = ArrayList<String>()
        for (part in parts) out += app(part, apps, lang) ?: return null to part
        return out.distinct().takeIf { it.size == parts.size } to segment
    }

    /** Null: not a layout command. [lang]: the command's language (its phrase table, [LayoutPhrases]). */
    fun parse(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): Request? {
        val p = LayoutPhrases.of(lang)
        val c = p.clean(command)
        if (c.isEmpty()) return null
        for (r in p.exitAll) if (r.containsMatchIn(c)) return Request.Exit(null)
        for (r in p.exitKeep) r.find(c)?.let { m ->
            val name = m.groupValues[1]
            return app(name, apps, lang)?.let { Request.Exit(it) } ?: Request.Unknown(name)
        }
        for (r in p.popup) r.find(c)?.let { m -> val n = m.groupValues[1]; return app(n, apps, lang)?.let { Request.Popup(it) } ?: Request.Unknown(n) }
        val pos = p.positioned(c)
        if (pos.size >= 2) {
            val sides = pos.map { it.side }
            val stacked = sides.all { it == LayoutPhrases.Side.TOP || it == LayoutPhrases.Side.BOTTOM }
            val side = sides.all { it == LayoutPhrases.Side.LEFT || it == LayoutPhrases.Side.RIGHT }
            if (stacked || side) {
                val ordered = pos.sortedBy { if (it.side == LayoutPhrases.Side.LEFT || it.side == LayoutPhrases.Side.TOP) 0 else 1 }
                val resolved = ordered.map { m -> app(m.segment, apps, lang) ?: return Request.Unknown(m.segment) }
                if (resolved.distinct().size == resolved.size) {
                    return Request.Split(resolved, if (stacked) Arrangement.STACKED else Arrangement.SIDE_BY_SIDE)
                }
            }
        }
        for (r in p.triple) r.find(c)?.let { m ->
            val (l, missing) = list(m.groupValues[1], apps, p, lang)
            return if (l != null && l.size == 3) Request.Split(l, Arrangement.ANY) else Request.Unknown(missing ?: m.groupValues[1])
        }
        for (r in p.pair) r.find(c)?.let { m ->
            val (l, missing) = list(m.groupValues[1], apps, p, lang)
            if (l == null || l.size != 2) return Request.Unknown(missing ?: m.groupValues[1])
            return Request.Split(l, p.arrangement(m.groupValues[2]))
        }
        return null
    }

    /** A visible task of display 0, from `am stack list`. */
    data class Shown(val taskId: Int, val pkg: String, val bounds: Bounds)

    private val ROOT = Regex("""^RootTask id=\d+ .*displayId=(\d+)""")
    private val TASK = Regex("""^\s*taskId=(\d+): ([\w.]+)/\S+ bounds=\[(-?\d+),(-?\d+)\]\[(-?\d+),(-?\d+)\].*?visible=true""")

    fun shown(stack: String): List<Shown> {
        val out = ArrayList<Shown>()
        var d = -1
        for (line in stack.lineSequence()) {
            ROOT.find(line)?.let { d = it.groupValues[1].toInt(); return@let }
            val m = TASK.find(line) ?: continue
            if (d != 0) continue
            val (l, t, r, b) = (3..6).map { m.groupValues[it].toInt() }
            out += Shown(m.groupValues[1].toInt(), m.groupValues[2], Bounds(l, t, r, b))
        }
        return out
    }

    /**
     * The task of [pkg] to move or keep: the one shown on display 0 (several tasks in one place: the newest, the
     * trampoline's — device, 2026-12-18: Settings 48283 over Maps 48282), else the top one of any display.
     */
    fun taskToUse(stack: String, pkg: String): Int? =
        shown(stack).filter { it.pkg == pkg }.maxByOrNull { it.taskId }?.taskId ?: tasksOf(stack, pkg).firstOrNull()

    /**
     * 「2画面をやめて」: the tasks to keep in front when ending the split, best first — only tasks shown now, one per
     * place (the newest there: a stale task still listed in a stage is never the one), [keep]'s first, protected last.
     */
    fun exitCandidates(shown: List<Shown>, keep: String?, protectedApps: Set<String>): List<Int> {
        val perPlace = shown.groupBy { it.bounds }.values.map { l -> l.maxBy { it.taskId } }
        return perPlace.sortedWith(compareBy({ it.pkg != keep }, { it.pkg in protectedApps }, { -it.taskId })).map { it.taskId }
    }

    /** Task ids of [pkg] in `am stack list` (any display, visible or not), most recent (top) first. */
    fun tasksOf(stack: String, pkg: String): List<Int> =
        Regex("""^\s*taskId=(\d+): ${Regex.escape(pkg)}/""", RegexOption.MULTILINE).findAll(stack).map { it.groupValues[1].toInt() }.toList()

    /** Result check for a split of [apps] (position order) on a [screen]-sized display. Null = as requested. */
    sealed interface Check {
        data object Ok : Check
        /** Built, but the device arranged it the other way (e.g. 上下 asked, left/right possible only). */
        data class OtherArrangement(val got: Arrangement) : Check
        data class Failed(val reason: String) : Check
    }

    fun arrangementOf(a: Bounds, b: Bounds): Arrangement? = when {
        a.right <= b.left || b.right <= a.left -> Arrangement.SIDE_BY_SIDE
        a.bottom <= b.top || b.bottom <= a.top -> Arrangement.STACKED
        else -> null
    }

    fun check(shown: List<Shown>, apps: List<String>, want: Arrangement, screen: Bounds): Check {
        val panes = apps.map { p -> shown.filter { it.pkg == p && it.bounds != screen }.maxByOrNull { it.bounds.width.toLong() * it.bounds.height } }
        if (panes.any { it == null }) return Check.Failed("not every app is in a pane")
        val bs = panes.map { it!!.bounds }
        for (i in bs.indices) for (j in i + 1 until bs.size) if (arrangementOf(bs[i], bs[j]) == null) return Check.Failed("panes overlap")
        val got = arrangementOf(bs[0], bs[1])!!
        // Order: the first app left of / above the second.
        val ordered = if (got == Arrangement.SIDE_BY_SIDE) bs[0].left < bs[1].left else bs[0].top < bs[1].top
        if (!ordered) return Check.Failed("wrong order")
        return if (want != Arrangement.ANY && want != got) Check.OtherArrangement(got) else Check.Ok
    }

    /** A pop-up: the app shown in a window smaller than the display. */
    fun isPopup(shown: List<Shown>, app: String, screen: Bounds): Boolean =
        shown.any { it.pkg == app && it.bounds != screen && it.bounds.width < screen.width && it.bounds.height < screen.height }

    /**
     * 「全画面にして」 with a pop-up shown: the pop-up to make fullscreen — [keep]'s when it is a pop-up, else (no split
     * shown) the top-most pop-up ([shown] is in stack order, top first). Null: no pop-up to maximise (split exit or nothing).
     */
    fun popupToMaximize(shown: List<Shown>, screen: Bounds, keep: String?): Shown? {
        val pops = shown.filter { isPopup(listOf(it), it.pkg, screen) && !(isSplit(shown, screen) && splitMember(it, shown, screen)) }
        keep?.let { k -> pops.firstOrNull { it.pkg == k }?.let { return it } }
        return if (isSplit(shown.filter { it !in pops }, screen) && keep != null) null else pops.firstOrNull()
    }

    /** [s] is one of the tiled (non-overlapping) windows of the split in [shown]. */
    private fun splitMember(s: Shown, shown: List<Shown>, screen: Bounds): Boolean =
        shown.filter { it != s && it.bounds != screen }.none { o ->
            s.bounds.left < o.bounds.right && o.bounds.left < s.bounds.right && s.bounds.top < o.bounds.bottom && o.bounds.top < s.bounds.bottom
        } && shown.count { it.bounds != screen } >= 2

    /** Split screen on display 0 (2+ apps shown in windows smaller than the display, not overlapping). */
    fun isSplit(shown: List<Shown>, screen: Bounds): Boolean {
        // Several tasks of one stage share its bounds (device, 2026-12-18: Maps 48282 and Settings 48283 both listed in
        // the right stage): one place each.
        val small = shown.filter { it.bounds != screen }.distinctBy { it.bounds }
        return small.size >= 2 && small.zipWithNext().all { (a, b) -> arrangementOf(a.bounds, b.bounds) != null }
    }

    /** WMShell side-stage position for the app at [index] of a 2-app split: 0 = left / top. */
    fun position(index: Int): Int = if (index == 0) 0 else 1

    /** Asked before building a split while the owner's earlier split is still kept in the background. */
    val HIDDEN_SPLIT = ModeMessages.Ja.hiddenSplit

    private val SPLIT_ACTIVE = Regex("""is(Multi)?SplitActive=true""")
    private val STAGE_TASK = Regex("""task=(\d+) listener=StageTaskListener\(mId=\w+[^\n]*?pkg=([\w.]+)""")

    /**
     * WMShell dump (`dumpsys activity service SystemUIService WMShell`) → the app tasks of a split that is still active
     * but not on screen (One UI keeps it when the owner goes Home: isMultiSplitActive=true, isMultiSplitScreenVisible=
     * false). `moveToSideStage` would reuse that split and push the owner's apps out, so Contralto asks first. Empty: none.
     * Dump order: the app tasks come before the stage containers (checked on the Fold, 2026-12-18).
     */
    fun hiddenSplit(wmshell: String): List<Int> {
        if (!SPLIT_ACTIVE.containsMatchIn(wmshell)) return emptyList()
        val visible = Regex("""is(?:Multi)?Split(?:Screen)?Visible=true""").containsMatchIn(wmshell)
        if (visible) return emptyList()
        return STAGE_TASK.findAll(wmshell).map { it.groupValues[1].toInt() }.distinct().toList()
    }

    val NOT_SPLITTABLE = ModeMessages.Ja.notSplittable

    enum class Fallback { FULLSCREEN, POPUP, NONE }

    fun fallbackAnswer(text: String?, lang: Lang = Lang.JA): Fallback {
        val p = LayoutPhrases.of(lang)
        return when {
            text == null -> Fallback.NONE
            p.answerPopup.containsMatchIn(text) -> Fallback.POPUP
            p.answerFull.containsMatchIn(text) -> Fallback.FULLSCREEN
            else -> Fallback.NONE
        }
    }
}
