package dev.contralto.app.bg

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.media.AudioManager
import android.view.Display
import android.view.accessibility.AccessibilityWindowInfo
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.mode.Panes
import dev.contralto.core.rules.CrossApp

/** Split-screen awareness for foreground commands: which pane Contralto may work in (see [Panes]). */
interface PaneGate {
    fun choose(command: String): Panes.Choice
    /** Re-reads the panes of display 0. */
    fun panes(): List<Panes.Pane>
    val workSide: Panes.Side?
    /** An app's label (for what Contralto says). */
    fun label(pkg: String): String = pkg
}

/** Reads the application windows of display 0 and which apps play media. */
class AndroidPaneGate(
    private val svc: AccessibilityService,
    private val apps: () -> List<AppEntry>,
    private val settings: ExecutionSettings,
) : PaneGate {
    override val workSide: Panes.Side? get() = settings.workPane
    override fun label(pkg: String): String = apps().firstOrNull { it.packageName == pkg }?.label ?: pkg

    override fun panes(): List<Panes.Pane> {
        val wins = runCatching { svc.windows }.getOrNull().orEmpty()
            .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION && it.displayId == Display.DEFAULT_DISPLAY }
        if (wins.size < 2) return wins.map { pane(it, emptySet(), false) }
        val playing = playing()
        val unknownAudio = playing == null && svc.getSystemService(AudioManager::class.java)?.isMusicActive == true
        return wins.map { pane(it, playing.orEmpty(), unknownAudio) }
    }

    private fun pane(w: AccessibilityWindowInfo, playing: Set<String>, unknownAudio: Boolean): Panes.Pane {
        val r = Rect().also { w.getBoundsInScreen(it) }
        val pkg = runCatching { w.root?.packageName?.toString() }.getOrNull()
        // Audio playing but not attributable (no Shizuku): every pane might be the one playing; be careful.
        return Panes.Pane(w.id, pkg, Bounds(r.left, r.top, r.right, r.bottom), w.isFocused, w.isActive,
            playingMedia = pkg in playing || unknownAudio, layer = w.layer)
    }

    /** Packages with a PLAYING media session (Shizuku `dumpsys media_session`), null when unknown. */
    private fun playing(): Set<String>? =
        if (ShizukuShell.status() != ShizukuShell.Status.READY) null
        else runCatching { Panes.playingPackages(ShizukuShell.exec("dumpsys", "media_session", quiet = true).out) }.getOrNull()

    /**
     * Back is safe in [p]: its task has another activity (Shizuku: am stack list + `dumpsys activity activities`; the
     * Recents line of a split task — type=undefined — carries no sz). Unknown → false.
     */
    fun backAllowed(p: Panes.Pane): Boolean {
        if (ShizukuShell.status() != ShizukuShell.Status.READY) return false
        val task = Panes.taskAt(ShizukuShell.exec("am", "stack", "list", quiet = true).out, p.bounds) ?: return false
        return Panes.backAllowed(Panes.activityCount(ShizukuShell.exec("dumpsys", "activity", "activities", quiet = true).out, task))
    }

    @Volatile private var navCheckedAt = 0L
    @Volatile private var navCached = false

    /**
     * Google Maps is navigating in some window of the main display (its texts show a manoeuvre and minutes). Read-only,
     * bounded (≤ 400 nodes), cached 5 s.
     */
    fun mapsNavigating(): Boolean {
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - navCheckedAt < 5_000) return navCached
        val labels = ArrayList<String>()
        runCatching {
            for (w in svc.windows) {
                if (w.displayId != Display.DEFAULT_DISPLAY || w.type != AccessibilityWindowInfo.TYPE_APPLICATION) continue
                val root = runCatching { w.root }.getOrNull() ?: continue
                if (root.packageName?.toString() != dev.contralto.core.mode.Driving.MAPS) continue
                val q = ArrayDeque<android.view.accessibility.AccessibilityNodeInfo>().apply { add(root) }
                var n = 0
                while (q.isNotEmpty() && n++ < 400) {
                    val x = q.removeFirst()
                    listOfNotNull(x.text, x.contentDescription).forEach { labels += it.toString() }
                    for (i in 0 until x.childCount) x.getChild(i)?.let { q.add(it) }
                }
            }
        }
        // Guidance on while Maps shows its search / overview screen: the navigation service is still in the foreground.
        navCached = dev.contralto.core.mode.Driving.isNavigatingLabels(labels) || (ShizukuShell.status() == ShizukuShell.Status.READY &&
            runCatching { dev.contralto.core.mode.Driving.navigationServiceRunning(
                ShizukuShell.exec("dumpsys", "activity", "services", dev.contralto.core.mode.Driving.MAPS, quiet = true).out) }.getOrDefault(false))
        navCheckedAt = now
        return navCached
    }

    override fun choose(command: String): Panes.Choice {
        val p = panes()
        if (!Panes.isSplit(p)) return Panes.Choice.Whole
        val lang = dev.contralto.app.CommandLang.current // set before the surface is entered
        // Layout commands (build / end a split, pop-up) act on the whole screen through WMShell, not inside a pane.
        if (dev.contralto.core.mode.Layouts.parse(command, apps(), lang) != null) return Panes.Choice.Whole
        // Navigation commands go to the Maps pane even if it is the owner's (named-app rule), whatever the work pane.
        if (dev.contralto.core.mode.Driving.parse(command, lang, navigating = ::mapsNavigating) != null) {
            p.firstOrNull { it.pkg == dev.contralto.core.mode.Driving.MAPS }?.let { return Panes.Choice.Target(it) }
        }
        val now = android.os.SystemClock.elapsedRealtime()
        val recent = lastPane?.takeIf { now - it.second <= Panes.CONTINUITY_MS }?.first
        // A settings page (「設定でWi-Fiを開いて」): on the owner's screen, in a pane it may replace — never the background
        // unless asked (「裏で」) or every pane is protected.
        if (dev.contralto.core.mode.SettingsPages.requested(command, lang) != null) return Panes.settingsPane(p, settings.workPane, recent = recent)
        val named = CrossApp.mentions(command, apps(), lang).flatten().toSet()
        return Panes.choose(p, named, settings.workPane, cue = Panes.cuePackages(command, lang), recent = recent).also { c ->
            (c as? Panes.Choice.Target)?.pane?.pkg?.let { lastPane = it to now } // the pane this conversation is about
            (c as? Panes.Choice.LaunchInto)?.apps?.firstOrNull()?.let { lastPane = it to now }
        }
    }

    /** The app of the pane Contralto last worked in, and when (elapsedRealtime). */
    @Volatile private var lastPane: Pair<String, Long>? = null
}
