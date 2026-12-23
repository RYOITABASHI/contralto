package dev.contralto.core.mode

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.mode.Panes.Choice
import dev.contralto.core.mode.Panes.Pane
import dev.contralto.core.mode.Panes.Side
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class PanesTest {
    // A protected app (the owner's setting, empty by default).
    @kotlin.test.BeforeTest fun protect() { Panes.protectedApps = setOf("com.example.protected") }
    @kotlin.test.AfterTest fun unprotect() { Panes.protectedApps = emptySet() }

    private val left = Bounds(0, 0, 928, 2160)
    private val right = Bounds(928, 0, 1856, 2160)
    private val chrome = Pane(1, "com.android.chrome", left)
    private val youtube = Pane(2, "com.google.android.youtube", right, focused = true, playingMedia = true)
    private val prot = Pane(3, "com.example.protected", right, focused = true)

    @Test fun notSplitMeansWholeScreen() {
        assertEquals(Choice.Whole, Panes.choose(listOf(chrome), emptySet()))
        assertEquals(Choice.Whole, Panes.choose(listOf(chrome, chrome.copy(windowId = 9, bounds = right)), emptySet())) // one app, two panes
    }

    @Test fun theNamedAppsPaneIsTheTargetEvenIfItPlaysMedia() {
        assertEquals(Choice.Target(chrome), Panes.choose(listOf(chrome, youtube), setOf("com.android.chrome")))
        assertEquals(Choice.Target(youtube), Panes.choose(listOf(chrome, youtube), setOf("com.google.android.youtube")))
    }

    @Test fun noAppNamedAvoidsTheMediaPaneEvenWhenFocused() {
        assertEquals(Choice.Target(chrome), Panes.choose(listOf(chrome, youtube), emptySet()))
        val both = listOf(chrome.copy(playingMedia = true), youtube)
        assertTrue(Panes.choose(both, emptySet()) is Choice.Background)
    }

    @Test fun theProtectedAppIsAlwaysProtected() {
        assertEquals(Choice.Target(chrome), Panes.choose(listOf(chrome, prot), emptySet()))
        assertTrue(Panes.choose(listOf(chrome, prot), setOf("com.example.protected")) is Choice.Background)
    }

    /** Device, 2026-12-18: Chrome | Maps split, 「設定でWi-Fiを開いて」 ran on the virtual display and nothing changed. */
    @Test fun aSettingsPageGoesToThePaneItReplacesNotTheBackground() {
        val maps = Pane(4, "com.google.android.apps.maps", right, focused = true)
        // The focused pane that is not protected.
        assertEquals(Choice.Target(maps), Panes.settingsPane(listOf(chrome, maps)))
        val chromeFocused = chrome.copy(focused = true)
        assertEquals(Choice.Target(chromeFocused), Panes.settingsPane(listOf(chromeFocused, maps.copy(focused = false))))
        // A Settings pane already shown takes the page.
        val settings = Pane(5, "com.android.settings", left)
        assertEquals(Choice.Target(settings), Panes.settingsPane(listOf(settings, maps)))
        // Never the protected app's pane or one playing media; the other one even when those are focused.
        assertEquals(Choice.Target(chrome), Panes.settingsPane(listOf(chrome, prot)))
        assertEquals(Choice.Target(chrome), Panes.settingsPane(listOf(chrome, youtube)))
        // No other pane without a focus: the active, else the largest.
        val chromeActive = chrome.copy(active = true)
        assertEquals(Choice.Target(chromeActive), Panes.settingsPane(listOf(chromeActive, maps.copy(focused = false))))
        // Only when no pane may be replaced: the background.
        assertTrue(Panes.settingsPane(listOf(chrome.copy(playingMedia = true), prot)) is Choice.Background)
        // The designated work pane, as for any command.
        assertEquals(Choice.Target(chrome), Panes.settingsPane(listOf(chrome, maps), Side.LEFT))
        assertTrue(Panes.settingsPane(listOf(chrome, prot), Side.RIGHT) is Choice.Background)
        // Not split: the whole screen.
        assertEquals(Choice.Whole, Panes.settingsPane(listOf(chrome)))
    }

    @Test fun launchingAnAppNotOnScreenGoesIntoAPaneOnScreen() {
        // 「YouTubeで…」 while Chrome | Maps: the app is launched into the pane a Settings page would replace (the focused,
        // not protected, not playing one), never silently into the background.
        val maps = Pane(2, Driving.MAPS, right, focused = true)
        assertEquals(Choice.LaunchInto(maps, setOf("com.google.android.youtube")), Panes.choose(listOf(chrome, maps), setOf("com.google.android.youtube")))
        assertEquals(Choice.LaunchInto(chrome, setOf("com.google.android.youtube")),
            Panes.choose(listOf(chrome, maps.copy(focused = false)), setOf("com.google.android.youtube"), recent = "com.android.chrome"))
        // Same pane as a Settings page would take.
        assertEquals(Panes.settingsPane(listOf(chrome, maps)), Choice.Target(maps))
        // The media pane is never replaced: the other one.
        assertEquals(Choice.LaunchInto(chrome, setOf("com.android.settings")), Panes.choose(listOf(chrome, youtube), setOf("com.android.settings")))
        // The protected app's pane neither.
        assertEquals(Choice.LaunchInto(chrome, setOf("com.google.android.youtube")), Panes.choose(listOf(chrome, prot), setOf("com.google.android.youtube")))
        // No pane may be replaced: the background, said as such.
        assertEquals(Choice.Background(Panes.NAMED_NOT_SHOWN, setOf("com.android.settings")),
            Panes.choose(listOf(chrome.copy(playingMedia = true), prot), setOf("com.android.settings")))
        // A designated work pane stays the only place.
        assertEquals(Choice.LaunchInto(chrome, setOf("com.google.android.youtube")), Panes.choose(listOf(chrome, maps), setOf("com.google.android.youtube"), Side.LEFT))
    }

    @Test fun aWorkPaneConfinesAndAllowsLaunchingIntoIt() {
        val panes = listOf(chrome, prot)
        assertEquals(Choice.Target(chrome), Panes.choose(panes, emptySet(), Side.LEFT))
        assertEquals(Choice.LaunchInto(chrome, setOf("com.android.settings")), Panes.choose(panes, setOf("com.android.settings"), Side.LEFT))
        assertTrue(Panes.choose(panes, emptySet(), Side.RIGHT) is Choice.Background) // the work side shows the protected app
        assertTrue(Panes.choose(panes, emptySet(), Side.TOP) is Choice.Background) // side by side, not stacked
    }

    @Test fun topBottomSplitOnTheCoverScreen() {
        val top = Pane(5, "com.android.settings", Bounds(0, 0, 968, 1180))
        val bottom = Pane(6, "com.example.protected", Bounds(0, 1196, 968, 2376))
        assertEquals(top, Panes.paneAt(listOf(top, bottom), Side.TOP))
        assertEquals(bottom, Panes.paneAt(listOf(top, bottom), Side.BOTTOM))
        assertNull(Panes.paneAt(listOf(top, bottom), Side.LEFT))
        assertEquals(Choice.Target(top), Panes.choose(listOf(top, bottom), emptySet(), Side.TOP))
    }

    @Test fun cropMapsNodesIntoThePaneAndBack() {
        val s = ScreenSnapshot("p", null, 1856, 2160, listOf(UiNode(0, -1, bounds = Bounds(1000, 100, 1100, 200))))
        val c = Panes.crop(s, youtube)
        assertEquals(928, c.screenWidth)
        assertEquals(Bounds(72, 100, 172, 200), c.nodes[0].bounds)
        assertEquals(1050 to 150, Panes.toScreen(youtube, 122, 150))
    }

    @Test fun gesturesAreConfinedToThePaneAndHomeIsRefused() {
        assertEquals(Action.Tap(1000, 150), Panes.confine(Action.Tap(72, 150), youtube).first)
        assertNull(Panes.confine(Action.Tap(950, 150), youtube).first) // maps to x=1878: off the pane
        assertNull(Panes.confine(Action.Swipe(10, 10, 10, 3000), chrome).first)
        assertNull(Panes.confine(Action.Home, chrome).first)
        assertNull(Panes.confine(Action.LaunchApp("com.android.settings"), chrome).first)
        assertEquals(Action.LaunchApp("com.android.settings"), Panes.confine(Action.LaunchApp("com.android.settings"), chrome, launchIntoPane = true).first)
        // Chrome's pane: the URL goes into its own address bar (allowed); never into another app's pane.
        assertEquals(Action.OpenUrl("https://example.com"), Panes.confine(Action.OpenUrl("https://example.com"), chrome).first)
        assertNull(Panes.confine(Action.OpenUrl("https://example.com", "com.sec.android.app.sbrowser"), chrome).first)
        assertNull(Panes.confine(Action.OpenUrl("https://example.com"), youtube).first)
        // Contralto's own keyboard left up in another pane: blocked area, no waiting.
        val ime = Bounds(0, 1400, 900, 2160)
        assertEquals(Panes.Keyboard.Ours(ime), Panes.keyboard(ime, 77, youtube, contraltoTyped = setOf(77)))
        assertEquals(Panes.Keyboard.Owners, Panes.keyboard(ime, 77, youtube))
        assertEquals(Action.Back, Panes.confine(Action.Back, chrome).first)
        assertEquals(Bounds(928, 0, 1000, 100), Panes.clamp(Bounds(800, -50, 1000, 100), youtube))
        assertNull(Panes.clamp(Bounds(0, 0, 900, 100), youtube))
    }

    @Test fun playingMediaSessionsFromDumpsys() {
        val dump = """
            |  Sessions Stack - have 2 sessions:
            |    YouTube com.google.android.youtube/MediaSession (userId=0)
            |      package=com.google.android.youtube
            |      active=true
            |      state=PlaybackState {state=PLAYING(3), position=1000, buffered position=0, speed=1.0}
            |    Spotify com.spotify.music/session (userId=0)
            |      package=com.spotify.music
            |      active=false
            |      state=PlaybackState {state=PAUSED(2), position=0}
        """.trimMargin()
        assertEquals(setOf("com.google.android.youtube"), Panes.playingPackages(dump))
        assertEquals(setOf("a.b"), Panes.playingPackages("      package=a.b\n      state=PlaybackState {state=3, position=0}"))
    }

    @Test fun backOnlyWhenThePaneTaskHasAnotherActivity() {
        val stack = """RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0
  taskId=7: unknown bounds=[0,0][1856,2160] userId=0 visible=true topActivity=x
  taskId=48208: com.android.settings/com.android.settings.Settings bounds=[937,0][1856,2160] userId=0 visible=true topActivity=x
  taskId=48119: com.example.protected/.Main bounds=[0,0][920,2160] userId=0 visible=true topActivity=x
RootTask id=9 bounds=[0,0][1856,2160] displayId=17 userId=0
  taskId=500: a/.B bounds=[937,0][1856,2160] userId=0 visible=true"""
        assertEquals(48208, Panes.taskAt(stack, Bounds(937, 0, 1856, 2160)))
        assertNull(Panes.taskAt(stack, Bounds(900, 0, 1856, 2160)))
        val recents = "  * Recent #0: Task{f6f2fc4 #48208 type=standard A=1000:com.android.settings.root U=0 visible=true sz=1}\n" +
            "  * Recent #1: Task{55c2374 #48206 type=standard A=10350:x U=0 visible=false sz=3}"
        assertEquals(1, Panes.activityCount(recents, 48208))
        assertEquals(3, Panes.activityCount(recents, 48206))
        assertNull(Panes.activityCount(recents, 4820))
        // Seen on the Fold: a split task's Recents line has no sz; `dumpsys activity activities` has it.
        assertNull(Panes.activityCount("  * Recent #0: Task{cae272c #48204 type=undefined A=1000:com.android.settings.root}", 48204))
        val acts = "      * Task{cae272c #48204 type=undefined A=1000:com.android.settings.root U=0 rootTaskId=4 visible=true " +
            "visibleRequested=true mode=multi-window stage=side/left translucent=false sz=2}\n" +
            "            rootOfTask=false task=Task{cae272c #48204 type=undefined A=1000:com.android.settings.root}"
        assertEquals(2, Panes.activityCount(acts, 48204))
        assertTrue(!Panes.backAllowed(1)) // the 2026-12-18 split loss: Back on Settings' top level finished the task
        assertTrue(!Panes.backAllowed(null))
        assertTrue(Panes.backAllowed(2))
    }

    @Test fun homeCommandsAreRecognisedForTheSplitAnswer() {
        assertTrue(Panes.isHomeCommand("ホームに戻って"))
        assertTrue(Panes.isHomeCommand("ホーム画面へ"))
        assertTrue(!Panes.isHomeCommand("戻って"))
        assertTrue(!Panes.isHomeCommand("設定を開いて"))
    }

    @Test fun autoIsThePaneWithoutProtectedInAnyArrangementOrRatio() {
        val wide = listOf(Pane(1, "com.android.settings", Bounds(0, 0, 1300, 2160)), Pane(2, "com.example.protected", Bounds(1312, 0, 1856, 2160)))
        assertEquals(wide[0], Panes.paneAt(wide, Side.AUTO))
        val stacked = listOf(Pane(1, "com.example.protected", Bounds(0, 0, 1856, 600)), Pane(2, "com.android.settings", Bounds(0, 612, 1856, 2160)))
        assertEquals(stacked[1], Panes.paneAt(stacked, Side.AUTO))
        assertEquals(Choice.Target(stacked[1]), Panes.choose(stacked, emptySet(), Side.AUTO))
        assertNull(Panes.paneAt(listOf(wide[0], wide[0].copy(windowId = 3, pkg = "x", bounds = Bounds(0, 0, 1, 1)), wide[1]), Side.AUTO)) // ambiguous
        assertEquals(Side.AUTO, Side.parse("auto"))
    }

    @Test fun sideStagePositionAndLayoutComeFromBoundsOnly() {
        val a = Pane(1, "a", Bounds(0, 0, 1856, 600)); val b = Pane(2, "b", Bounds(0, 612, 1856, 2160))
        assertEquals(0, Panes.sideStagePosition(listOf(a, b), a))
        assertEquals(1, Panes.sideStagePosition(listOf(a, b), b))
        val l = Pane(3, "l", Bounds(0, 0, 400, 2160)); val r = Pane(4, "r", Bounds(412, 0, 1856, 2160))
        assertEquals(1, Panes.sideStagePosition(listOf(l, r), r))
        assertNull(Panes.sideStagePosition(listOf(l, Pane(5, "pop", Bounds(100, 100, 900, 900))), l))
        assertEquals(Panes.layout(listOf(a, b)), Panes.layout(listOf(b, a)))
        assertTrue(Panes.layout(listOf(a, b)) != Panes.layout(listOf(a, b.copy(bounds = Bounds(0, 700, 1856, 2160)))))
    }

    @Test fun keyboardOwnershipAndTheAreaItBlocks() {
        val ime = Bounds(928, 1300, 1856, 2160)
        assertEquals(Panes.Keyboard.None, Panes.keyboard(null, 2, youtube))
        assertEquals(Panes.Keyboard.Ours(ime), Panes.keyboard(ime, youtube.windowId, youtube)) // Contralto's TypeText raised it
        assertEquals(Panes.Keyboard.Owners, Panes.keyboard(ime, chrome.windowId, youtube)) // the owner types in the other pane
        assertEquals(Panes.Keyboard.Owners, Panes.keyboard(ime, null, youtube))
        // Gestures never land on Contralto's own keyboard; nodes under it are hidden.
        assertNull(Panes.confine(Action.Tap(100, 1500), youtube, blocked = ime).first)
        assertEquals(Action.Tap(1028, 500), Panes.confine(Action.Tap(100, 500), youtube, blocked = ime).first)
        assertNull(Panes.confine(Action.Swipe(100, 500, 100, 1500), youtube, blocked = ime).first)
        val s = ScreenSnapshot("p", null, 1856, 2160, listOf(
            UiNode(0, -1, bounds = Bounds(1000, 100, 1100, 200)), UiNode(1, -1, bounds = Bounds(1000, 1600, 1100, 1700))))
        val c = Panes.crop(s, youtube, ime)
        assertTrue(c.nodes[0].visibleToUser)
        assertTrue(!c.nodes[1].visibleToUser)
        assertTrue(!Panes.takesFocus(Action.Answer("x")))
        assertTrue(Panes.takesFocus(Action.ClickNode(1)))
        assertTrue(Panes.takesFocus(Action.Back))
    }

    @Test fun threePanesLeftColumnPlusRightTopAndBottom() {
        // One UI 3-way split: a full-height left pane and the right column split top / bottom.
        val protL = Pane(1, "com.example.protected", Bounds(0, 0, 920, 2160))
        val mapsRT = Pane(2, "com.google.android.apps.maps", Bounds(937, 0, 1856, 1072), playingMedia = false)
        val musicRB = Pane(3, "com.spotify.music", Bounds(937, 1089, 1856, 2160), focused = true, playingMedia = true)
        val panes = listOf(protL, mapsRT, musicRB)
        assertTrue(Panes.isSplit(panes))
        // No app named: never the protected app, never the playing pane -> the Maps pane.
        assertEquals(Choice.Target(mapsRT), Panes.choose(panes, emptySet()))
        assertEquals(Choice.Target(musicRB), Panes.choose(panes, setOf("com.spotify.music"))) // named: allowed
        assertEquals(Choice.LaunchInto(mapsRT, setOf("com.android.settings")), Panes.choose(panes, setOf("com.android.settings")))
        // Work sides from bounds: top = the right-top pane (centre highest), bottom = right-bottom, left = the protected app.
        assertEquals(mapsRT, Panes.paneAt(panes, Side.TOP))
        assertEquals(musicRB, Panes.paneAt(panes, Side.BOTTOM))
        assertEquals(protL, Panes.paneAt(panes, Side.LEFT))
        assertTrue(Panes.choose(panes, emptySet(), Side.LEFT) is Choice.Background) // the work side is the protected app's
        assertNull(Panes.paneAt(panes, Side.AUTO)) // two unprotected panes: auto is ambiguous
        // Confinement inside the right-top pane: gestures never reach the pane below or the protected app's.
        assertNull(Panes.confine(Action.Tap(10, 1100), mapsRT).first) // y 1100 is below the pane (1072)
        assertNull(Panes.confine(Action.Swipe(400, 500, -100, 500), mapsRT).first) // into the protected app's pane
        assertEquals(Action.Tap(1337, 500), Panes.confine(Action.Tap(400, 500), mapsRT).first)
        assertEquals(1, Panes.sideStagePosition(listOf(protL, mapsRT), mapsRT))
        assertEquals(0, Panes.sideStagePosition(listOf(mapsRT, musicRB), mapsRT))
        assertEquals(Panes.layout(panes), Panes.layout(panes.reversed()))
    }

    @Test fun fourWindowsThreePanesPlusPopupOccludes() {
        // 3-way split (the protected app left, Maps right-top, Calculator right-bottom) + a Settings pop-up on top that overlaps
        // the protected app's pane and the right-top pane.
        val prot = Pane(1, "com.example.protected", Bounds(0, 0, 920, 2160), layer = 1)
        val maps = Pane(2, "com.google.android.apps.maps", Bounds(937, 0, 1856, 1072), layer = 2)
        val calc = Pane(3, "com.sec.android.app.popupcalculator", Bounds(937, 1089, 1856, 2160), layer = 3)
        val pop = Pane(4, "com.android.settings", Bounds(600, 300, 1400, 900), focused = true, layer = 5)
        val panes = listOf(prot, maps, calc, pop)
        assertTrue(Panes.isPopup(pop, panes))
        assertEquals(listOf(prot, maps, calc), Panes.tiled(panes))
        // Unnamed: never the pop-up (even focused), never the protected app.
        assertTrue((Panes.choose(panes, emptySet()) as Choice.Target).pane != pop)
        assertEquals(maps, Panes.paneAt(panes, Side.TOP))
        // Named pop-up app: work inside the pop-up.
        assertEquals(Choice.Target(pop), Panes.choose(panes, setOf("com.android.settings")))
        // the protected app as a pop-up is protected too.
        val protPop = pop.copy(pkg = "com.example.protected")
        assertTrue(Panes.choose(listOf(prot.copy(pkg = "x.a"), maps, calc, protPop), setOf("com.example.protected")) is Choice.Background)
        val ime = Panes.Layer(9, Bounds(937, 1500, 1856, 2160), 10, "ime")
        val layers = panes.map { Panes.Layer(it.windowId, it.bounds, it.layer, it.pkg) } + ime
        // Maps (right-top): the pop-up covers its part [937,300]-[1400,900]; the IME is not over it.
        val overMaps = Panes.occluders(maps, layers)
        assertEquals(listOf(Bounds(937, 300, 1400, 900)), overMaps)
        assertNull(Panes.confine(Action.Tap(100, 400), maps, above = overMaps).first) // screen (1037,400): under the pop-up
        assertEquals(Action.Tap(1537, 400), Panes.confine(Action.Tap(600, 400), maps, above = overMaps).first)
        assertNull(Panes.confine(Action.Swipe(100, 1000, 100, 500), maps, above = overMaps).first) // ends under it
        // The pop-up itself: only the IME is above, and it does not overlap -> its whole bounds are usable.
        assertTrue(Panes.occluders(pop, layers).isEmpty())
        assertEquals(Action.Tap(610, 310), Panes.confine(Action.Tap(10, 10), pop, above = Panes.occluders(pop, layers)).first)
        // Calculator: the IME covers its lower part; Contralto's own caption overlay is ignored.
        val caption = Panes.Layer(8, Bounds(937, 1089, 1856, 1300), 9, "dev.contralto.app")
        assertEquals(listOf(Bounds(937, 1500, 1856, 2160)), Panes.occluders(calc, layers + caption, ignore = setOf("dev.contralto.app")))
        // Nodes under the pop-up are hidden in the cropped snapshot of the Maps pane.
        val snap = ScreenSnapshot("com.google.android.apps.maps", null, 1856, 2160, listOf(
            UiNode(0, -1, bounds = Bounds(1000, 350, 1100, 450)), UiNode(1, -1, bounds = Bounds(1500, 350, 1600, 450))))
        val c = Panes.crop(snap, maps, above = overMaps)
        assertEquals(listOf(false, true), c.nodes.map { it.visibleToUser })
    }

    @Test fun splitEndedOnlyAfterItStaysGone() {
        fun s(t: Long, apps: Int, div: Boolean) = Panes.SplitSample(t, apps, div)
        // Swap seen on the Fold: Settings' window gone for a moment, the divider still shown -> transition.
        assertEquals(Panes.SplitVerdict.TRANSITION, Panes.splitVerdict(listOf(s(0, 1, true), s(150, 1, true), s(300, 1, true)), null))
        // Rotate: divider gone too, but only for 600 ms -> transition; then both apps are back -> split.
        assertEquals(Panes.SplitVerdict.TRANSITION, Panes.splitVerdict(listOf(s(0, 2, false), s(300, 1, false), s(600, 1, false)), null))
        assertEquals(Panes.SplitVerdict.SPLIT, Panes.splitVerdict(listOf(s(0, 1, false), s(700, 2, true)), null))
        // Really ended: one app, no divider for >= 1.5 s and WMShell agrees.
        val gone = (0..12).map { s(it * 150L, 1, false) }
        assertEquals(Panes.SplitVerdict.ENDED, Panes.splitVerdict(gone, false))
        assertEquals(Panes.SplitVerdict.ENDED, Panes.splitVerdict(gone, null)) // no Shizuku: time only
        assertEquals(Panes.SplitVerdict.TRANSITION, Panes.splitVerdict(gone, true)) // WMShell still has an active split
        // Gone long enough but the divider was seen 300 ms ago -> transition.
        assertEquals(Panes.SplitVerdict.TRANSITION, Panes.splitVerdict(gone.dropLast(2) + s(1650, 1, true) + s(1800, 1, false), false))
        assertEquals(true, Panes.shellSplitActive("isSplitActive=false\n isMultiSplitActive=true"))
        assertEquals(false, Panes.shellSplitActive("isSplitActive=false\n isMultiSplitActive=false"))
        assertNull(Panes.shellSplitActive("nothing"))
    }

    @Test fun backgroundNoticeSaysWhyAndThatTheScreenStays() {
        val c = Panes.choose(listOf(chrome.copy(pkg = "com.android.vending", playingMedia = true), youtube), setOf("com.android.chrome"))
        assertEquals(Choice.Background(Panes.NAMED_NOT_SHOWN, setOf("com.android.chrome")), c)
        val said = Panes.backgroundNotice(c as Choice.Background) { if (it == "com.android.chrome") "Chrome" else it }
        assertEquals("Chromeは今の画面に見えていないので、バックグラウンドで開きます。画面はこのままです", said)
        assertTrue("分割" !in said)
    }

    @Test fun unnamedCommandsFollowContentCuesThenTheRecentPaneThenFocus() {
        val ch = Pane(1, "com.android.chrome", Bounds(0, 0, 920, 2160))
        val st = Pane(2, "com.android.settings", Bounds(937, 0, 1856, 2160), focused = true)
        val panes = listOf(ch, st)
        // 「このページのタイトルを教えて」 while Settings has focus -> the browser pane.
        assertEquals(Choice.Target(ch), Panes.choose(panes, emptySet(), cue = Panes.cuePackages("このページのタイトルを教えて")))
        // 「戻って」: no cue -> the pane Contralto worked in last (Chrome), not the focused one.
        assertTrue(Panes.cuePackages("戻って").isEmpty())
        assertEquals(Choice.Target(ch), Panes.choose(panes, emptySet(), recent = "com.android.chrome"))
        // Nothing recent -> focus.
        assertEquals(Choice.Target(st), Panes.choose(panes, emptySet()))
        // A cue wins over the recent pane; a named app wins over both.
        assertEquals(Choice.Target(ch), Panes.choose(panes, emptySet(), cue = Panes.cuePackages("このサイトを下にスクロール"), recent = "com.android.settings"))
        assertEquals(Choice.Target(st), Panes.choose(panes, setOf("com.android.settings"), cue = Panes.cuePackages("ページ")))
        // A cue never selects a protected pane.
        val prot = Pane(3, "com.example.protected", Bounds(0, 0, 920, 2160))
        assertEquals(Choice.Target(st), Panes.choose(listOf(prot, st), emptySet(), cue = setOf("com.example.protected")))
        assertTrue("com.sec.android.app.clockpackage" in Panes.cuePackages("タイマーを止めて"))
    }
}
