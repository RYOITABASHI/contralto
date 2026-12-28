package dev.contralto.core.rules

import dev.contralto.core.Bounds
import dev.contralto.core.Resolution
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class ResolverHintsTest {
    private val r = RuleResolver()

    @Test fun flagsRoundTrip() {
        val h = ResolverHints.withFlags("intent=tap target=flags=x reason=no", listOf("screen-miss", "scrollable"))
        assertEquals(setOf("screen-miss", "scrollable"), ResolverHints.flags(h))
        assertTrue(ResolverHints.scrollMayReveal(h))
        assertEquals(emptySet(), ResolverHints.flags("intent=unknown reason=question"))
    }

    @Test fun missWithoutScrollableIsScreenMissOnly() {
        val b = S1Fixtures.Builder()
        b.add(text = "OK", clickable = true)
        val res = r.resolve("キャンセルを押して", b.build(), S1Fixtures.apps)
        assertIs<Resolution.NeedsBrain>(res)
        assertTrue(ResolverHints.isScreenMiss(res.hint))
        assertFalse(ResolverHints.scrollMayReveal(res.hint))
    }

    @Test fun missWithScrollableAsksForScroll() {
        val b = S1Fixtures.Builder()
        val list = b.add(cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, b = Bounds(0, 0, 1080, 2000))
        b.add(list, text = "OK", clickable = true)
        val res = r.resolve("キャンセルを押して", b.build(), S1Fixtures.apps)
        assertIs<Resolution.NeedsBrain>(res)
        assertTrue(ResolverHints.scrollMayReveal(res.hint), res.hint)
    }

    @Test fun zeroAreaScrollableDoesNotCount() {
        val b = S1Fixtures.Builder()
        b.add(cls = "android.webkit.WebView", scrollable = true, b = Bounds(0, 0, 0, 0))
        assertFalse(ResolverHints.hasScrollable(b.build()))
    }

    @Test fun zeroAreaAndOffScreenTargetsAreUnusable() {
        val b = S1Fixtures.Builder()
        b.add(desc = "Learn more", clickable = true, b = Bounds(0, 0, 0, 0))
        b.add(text = "次へ", clickable = true, b = Bounds(0, 3000, 300, 3100))
        val s = b.build()
        val learn = r.resolve("Learn moreを押して", s, S1Fixtures.apps)
        assertIs<Resolution.NeedsBrain>(learn)
        assertTrue(learn.hint.contains("zero-area"), learn.hint)
        assertIs<Resolution.NeedsBrain>(r.resolve("次へ押して", s, S1Fixtures.apps))
        // A zero-area text inside a real clickable row is fine: the row is the target.
        val b2 = S1Fixtures.Builder()
        val row = b2.add(cls = "android.widget.LinearLayout", clickable = true, b = Bounds(0, 100, 1000, 300))
        b2.add(row, text = "保存", b = Bounds(0, 0, 0, 0))
        val ok = r.resolve("保存を押して", b2.build(), S1Fixtures.apps)
        assertIs<Resolution.Resolved>(ok)
        assertEquals(dev.contralto.core.Action.ClickNode(row), ok.actions.single())
    }

    @Test fun scrollAreasOnePerPane() {
        val b = S1Fixtures.Builder(w = 1856, h = 2160)
        val left = b.add(cls = "android.widget.ScrollView", scrollable = true, b = Bounds(0, 0, 742, 2160))
        b.add(left, cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, b = Bounds(0, 862, 742, 2160))
        b.add(cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, b = Bounds(771, 200, 1856, 2160))
        b.add(cls = "androidx.viewpager.widget.ViewPager", scrollable = true, b = Bounds(58, 212, 684, 623)) // short carousel
        val areas = ResolverHints.scrollAreas(b.build())
        assertEquals(listOf(Bounds(771, 200, 1856, 2160), Bounds(0, 0, 742, 2160)), areas)
        val sw = ResolverHints.swipeUpIn(areas[1])
        assertTrue(sw.y1 > sw.y2 && sw.x1 == 371)
    }

    @Test fun sameContentDetectsEndOfList() {
        val s = S1Fixtures.settings
        assertTrue(ResolverHints.sameContent(s, s.copy(capturedAtMs = 5)))
        val moved = s.copy(nodes = s.nodes.map { if (it.id == 5) it.copy(bounds = Bounds(0, 0, 1, 1)) else it })
        assertFalse(ResolverHints.sameContent(s, moved))
        assertFalse(ResolverHints.sameContent(s, S1Fixtures.calculator))
    }

    @Test fun transientScreens() {
        val tiny = S1Fixtures.Builder().apply { repeat(5) { add(text = "x$it") } }.build()
        assertTrue(ResolverHints.looksTransient(tiny))
        assertTrue(ResolverHints.looksTransient(tiny.copy(packageName = "")))
        assertFalse(ResolverHints.looksTransient(tiny.copy(secure = true)))
        assertFalse(ResolverHints.looksTransient(S1Fixtures.settings))
        val popupRoot = S1Fixtures.settings.let { s ->
            s.copy(nodes = s.nodes.map { if (it.parentId < 0) it.copy(className = "android.widget.PopupWindow\$PopupDecorView") else it })
        }
        assertTrue(ResolverHints.looksTransient(popupRoot))
    }
}

class LeadingAppTest {
    private val apps = S1Fixtures.apps

    @Test fun appBeforeDeIsFound() {
        assertEquals("com.android.settings", RuleResolver.leadingApp("設定でディスプレイを開いて", apps)?.packageName)
        assertEquals("com.android.chrome", RuleResolver.leadingApp("Chromeでexample.comを開いて、このページのタイトルを教えて", apps)?.packageName)
        assertEquals("com.sec.android.app.clockpackage", RuleResolver.leadingApp("時計アプリでストップウォッチのタブを開いて", apps)?.packageName)
        assertEquals("com.sec.android.app.popupcalculator", RuleResolver.leadingApp("電卓で12かける3を計算して", apps)?.packageName)
        assertEquals("com.android.settings", RuleResolver.leadingApp("設定を開いて、Wi-Fiを見て", apps)?.packageName)
    }

    @Test fun noAppNoLaunch() {
        assertEquals(null, RuleResolver.leadingApp("このページを要約して", apps))
        assertEquals(null, RuleResolver.leadingApp("ここで一番上の記事を開いて", apps))
        assertEquals(null, RuleResolver.leadingApp("設定を開いて", apps)) // nothing after: a plain launch
        assertEquals(null, RuleResolver.leadingApp("メモで買い物リストを開いて", listOf(
            dev.contralto.core.AppEntry("メモ帳", "a.m1"), dev.contralto.core.AppEntry("メモアプリ", "a.m2")))) // ambiguous
    }
}

class AppAliasesTest {
    @Test fun brainPackageMapsToInstalledEquivalent() {
        val apps = S1Fixtures.apps
        assertEquals("com.sec.android.app.clockpackage", AppAliases.installedEquivalent("com.google.android.deskclock", apps)?.packageName)
        assertEquals(null, AppAliases.installedEquivalent("com.sec.android.app.clockpackage", apps)) // already installed
        assertEquals(null, AppAliases.installedEquivalent("com.unknown.app", apps))
    }

    @Test fun scrollAreaPartlyOffScreenIsClippedToTheScreen() {
        // A sliding panel's list from x=-1000: its centre was off screen and the swipe went to x=-178 (2026-12-18).
        val b = S1Fixtures.Builder(w = 1856, h = 2160)
        b.add(cls = "androidx.recyclerview.widget.RecyclerView", scrollable = true, b = Bounds(-1000, 300, 644, 2160))
        val areas = ResolverHints.scrollAreas(b.build())
        assertEquals(listOf(Bounds(0, 300, 644, 2160)), areas)
        val sw = ResolverHints.swipeUpIn(areas[0])
        assertTrue(sw.x1 in 0 until 1856 && sw.x2 in 0 until 1856, "$sw")
    }

    @Test fun scrollAreaWhollyOffScreenIsDropped() {
        val b = S1Fixtures.Builder(w = 1856, h = 2160)
        b.add(cls = "android.widget.ScrollView", scrollable = true, b = Bounds(-900, 0, -10, 2160))
        assertEquals(emptyList(), ResolverHints.scrollAreas(b.build()))
    }

    @Test fun swipeOnScreenIsKeptExactly() {
        val a = dev.contralto.core.Action.Swipe(1397, 1477, 1397, 683, 600)
        assertEquals(a, ResolverHints.clampSwipe(a, 1856, 2160))
        // A deliberate edge swipe by the brain (on screen) is not moved either.
        val edge = dev.contralto.core.Action.Swipe(2, 1000, 600, 1000)
        assertEquals(edge, ResolverHints.clampSwipe(edge, 1856, 2160))
    }

    @Test fun swipeBeyondOneEdgeIsSkipped() {
        assertEquals(null, ResolverHints.clampSwipe(dev.contralto.core.Action.Swipe(-178, 1589, -178, 969), 1856, 2160))
        assertEquals(null, ResolverHints.clampSwipe(dev.contralto.core.Action.Swipe(1900, 500, 2000, 900), 1856, 2160))
        assertEquals(null, ResolverHints.clampSwipe(dev.contralto.core.Action.Swipe(500, 2200, 500, 2500), 1856, 2160))
    }

    @Test fun swipeEndOffScreenIsMovedInsideClearOfTheEdgeZones() {
        val c = ResolverHints.clampSwipe(dev.contralto.core.Action.Swipe(900, 1800, 900, -300), 1856, 2160)!!
        assertEquals(900 to 1800, c.x1 to c.y1) // the on-screen start stays
        assertEquals(900, c.x2)
        assertEquals((2160 * ResolverHints.EDGE_Y).toInt(), c.y2) // not into the status bar / shade zone
        val side = ResolverHints.clampSwipe(dev.contralto.core.Action.Swipe(900, 1000, -50, 1000), 1856, 2160)!!
        assertEquals((1856 * ResolverHints.EDGE_X).toInt(), side.x2) // not into the Back gesture zone
    }

    @Test fun swipeTooShortAfterClampingIsSkipped() {
        // Starts just inside, ends just outside: after the inset the travel is under MIN_TRAVEL.
        assertEquals(null, ResolverHints.clampSwipe(dev.contralto.core.Action.Swipe(115, 1000, -5, 1000), 1856, 2160))
    }

    @Test fun unknownScreenSizeLeavesTheSwipeAlone() {
        val a = dev.contralto.core.Action.Swipe(-10, 10, 10, 10)
        assertEquals(a, ResolverHints.clampSwipe(a, 0, 0))
    }

    @kotlin.test.Test fun aLookIgnoresSmallThingsAndSeesAMove() {
        fun pic(x: Int, y: Int, size: Int) = Look.of(480, 960) { a, b -> if (a in x until x + size && b in y until y + size) 0 else -1 }
        val before = pic(60, 400, 60)
        kotlin.test.assertFalse(Look.same(before, pic(120, 400, 60)))
        kotlin.test.assertTrue(Look.same(before, pic(60, 400, 60)))
        kotlin.test.assertTrue(Look.same(pic(5, 5, 20), pic(300, 5, 20))) // the status bar
        kotlin.test.assertTrue(Look.same(before, null))
        kotlin.test.assertEquals(null, Look.of(20, 20) { _, _ -> 0 })
    }
}
