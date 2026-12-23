package dev.contralto.app.bg

import dev.contralto.core.Bounds
import dev.contralto.core.mode.Layouts
import dev.contralto.core.mode.Layouts.Arrangement
import dev.contralto.core.mode.Layouts.Request
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class LayoutBuilderTest {
    // A protected app (the owner's setting, empty by default).
    @kotlin.test.BeforeTest fun protect() { dev.contralto.core.mode.Panes.protectedApps = setOf("com.example.protected") }
    @kotlin.test.AfterTest fun unprotect() { dev.contralto.core.mode.Panes.protectedApps = emptySet() }

    private val screen = Bounds(0, 0, 1856, 2160)
    private val left = "[0,0][920,2160]"; private val right = "[937,0][1856,2160]"; private val full = "[0,0][1856,2160]"

    /** A tiny window manager: tasks (id, pkg, bounds) on display 0; the first is on top. */
    private class Fake(val splittable: Set<String>, val popupOk: Set<String> = emptySet()) : LayoutShell {
        val tasks = mutableListOf<Triple<Int, String, String>>()
        val calls = mutableListOf<String>()
        var nextId = 100
        override fun ready() = true
        override fun stackList() = tasks.mapIndexed { i, (id, p, b) ->
            "RootTask id=$id bounds=[0,0][1856,2160] displayId=0 userId=0\n  taskId=$id: $p/.M bounds=$b userId=0 visible=${i < 2 && (b != FULL || i == 0)}"
        }.joinToString("\n")
        override fun start(pkg: String, popup: Boolean): Boolean {
            calls += "start $pkg${if (popup) " popup" else ""}"
            val existing = tasks.firstOrNull { it.second == pkg }
            tasks.remove(existing)
            val b = if (popup && pkg in popupOk) "[400,500][1200,1500]" else FULL
            tasks.add(0, Triple(existing?.first ?: nextId++, pkg, b))
            return true
        }
        override fun toSideStage(taskId: Int, position: Int): Boolean {
            calls += "side $taskId $position"
            val t = tasks.first { it.first == taskId }
            if (t.second !in splittable) return true // refused silently, like the shell command
            val main = tasks.first { it.first != taskId }
            tasks.clear()
            tasks += Triple(taskId, t.second, if (position == 0) L else R)
            tasks += Triple(main.first, main.second, if (position == 0) R else L)
            return true
        }
        override fun exitSplit(taskId: Int): Boolean {
            calls += "exit $taskId"
            val t = tasks.first { it.first == taskId }
            tasks.removeAll { it.first == taskId }
            tasks.add(0, Triple(taskId, t.second, FULL))
            tasks.replaceAll { if (it.first == taskId) it else Triple(it.first, it.second, FULL) }
            return true
        }
        override fun popupToFullscreen(taskId: Int): Boolean {
            calls += "full $taskId"
            val t = tasks.first { it.first == taskId }
            tasks.remove(t); tasks.add(0, Triple(taskId, t.second, FULL))
            return true
        }
        companion object { const val FULL = "[0,0][1856,2160]"; const val L = "[0,0][920,2160]"; const val R = "[937,0][1856,2160]" }
    }

    private fun builder(f: Fake, answer: String? = null, yes: Boolean = true, asked: MutableList<String> = mutableListOf()) =
        LayoutBuilder(f, { screen }, { q -> asked += q; answer }, { q -> asked += q; yes }, { it.substringAfterLast('.') }, pause = {})

    @Test fun hiddenSplitIsAskedAboutFirst() = runBlocking {
        val dump = "isMultiSplitActive=true\nisMultiSplitScreenVisible=false\n" +
            "#18 task=48204 listener=StageTaskListener(mId=CELL, mVisible=false) wmMode=6 pkg=com.android.settings bounds=Rect(1)"
        val f = object : LayoutShell by Fake(splittable = setOf("a.maps", "b.yt")) { override fun wmshell() = dump }
        val asked = mutableListOf<String>()
        assertEquals("前の分割画面はそのままにしました",
            builder2(f, yes = false, asked = asked).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY)))
        assertEquals(listOf(Layouts.HIDDEN_SPLIT), asked)
        assertEquals(listOf(48204), Layouts.hiddenSplit(dump))
        assertEquals(emptyList(), Layouts.hiddenSplit(dump.replace("ScreenVisible=false", "ScreenVisible=true")))
        assertEquals(emptyList(), Layouts.hiddenSplit("isSplitActive=false\nisMultiSplitActive=false"))
    }

    private fun builder2(f: LayoutShell, yes: Boolean, asked: MutableList<String>) =
        LayoutBuilder(f, { screen }, { q -> asked += q; null }, { q -> asked += q; yes }, { it.substringAfterLast('.') }, pause = {})

    @Test fun splitLeftAndRightInTheAskedOrder() = runBlocking {
        val f = Fake(splittable = setOf("a.maps", "b.yt"))
        assertEquals("2画面にしました", builder(f).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.SIDE_BY_SIDE)))
        assertEquals(listOf("start a.maps", "start b.yt", "side 100 0"), f.calls)
        assertTrue(f.stackList().contains("a.maps/.M bounds=$left") && f.stackList().contains("b.yt/.M bounds=$right"))
    }

    @Test fun stackedAskedButOnlySideBySidePossibleIsSaid() = runBlocking {
        val f = Fake(splittable = setOf("a.maps"))
        val s = builder(f).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.STACKED))
        assertTrue(s.startsWith("2画面にしました") && s.contains("上下に分けられない"))
    }

    @Test fun notSplittableFallsBackToPopupThenAsks() = runBlocking {
        val f = Fake(splittable = emptySet())
        val asked = mutableListOf<String>()
        val s = builder(f, answer = "全画面で", asked = asked).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY))
        assertTrue("start a.maps popup" in f.calls && "start b.yt popup" in f.calls) // pop-up attempts first
        assertEquals(listOf(Layouts.NOT_SPLITTABLE), asked)
        assertTrue(s.endsWith("全画面で開きました"))
        val g = Fake(splittable = emptySet())
        assertEquals("そのままにしました", builder(g, answer = "やめて").run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY)))
    }

    @Test fun protInAPaneIsNeverRebuiltAround() = runBlocking {
        val f = Fake(splittable = setOf("a.maps", "com.example.protected"))
        f.tasks += Triple(1, "com.example.protected", Fake.L); f.tasks += Triple(2, "com.android.settings", Fake.R)
        val s = builder(f).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY))
        assertTrue(s.startsWith("保護しているアプリの画面はそのまま"))
        assertEquals(emptyList(), f.calls)
    }

    @Test fun popupAndExit() = runBlocking {
        val f = Fake(splittable = setOf("a.maps", "b.yt"), popupOk = setOf("c.calc"))
        assertEquals("calcをポップアップで開きました", builder(f).run(Request.Popup("c.calc")))
        val g = Fake(splittable = setOf("a.maps", "b.yt"))
        builder(g).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY))
        assertEquals("全画面に戻しました", builder(g).run(Request.Exit("b.yt")))
        assertTrue(g.calls.last() == "exit 101")
        assertEquals("今は2画面ではありません", builder(g).run(Request.Exit(null)))
    }

    @Test fun threeAppsAskForTwoPlusPopup() = runBlocking {
        val f = Fake(splittable = setOf("a.maps", "b.yt"), popupOk = setOf("c.calc"))
        val asked = mutableListOf<String>()
        val s = builder(f, asked = asked).run(Request.Split(listOf("a.maps", "b.yt", "c.calc"), Arrangement.ANY))
        assertTrue(asked.single().startsWith("3画面は自動では作れません"))
        assertTrue(s.startsWith("2画面にしました") && s.contains("ポップアップで開きました"))
        val g = Fake(splittable = setOf("a.maps", "b.yt"))
        assertEquals("やめました", builder(g, yes = false).run(Request.Split(listOf("a.maps", "b.yt", "c.calc"), Arrangement.ANY)))
        assertEquals(emptyList(), g.calls)
    }

    @Test fun popupGoesFullscreenOnExit() = runBlocking {
        val f = object : LayoutShell by Fake(splittable = emptySet()) {
            var stack = "RootTask id=7 bounds=[0,0][1856,2160] displayId=0 userId=0\n  taskId=7: c.calc/.M bounds=[400,500][1300,1600] userId=0 visible=true\n" +
                "RootTask id=5 bounds=[0,0][1856,2160] displayId=0 userId=0\n  taskId=5: h.home/.M bounds=[0,0][1856,2160] userId=0 visible=true\n"
            override fun stackList() = stack
            override fun popupToFullscreen(taskId: Int): Boolean { stack = stack.replace("[400,500][1300,1600]", "[0,0][1856,2160]"); return true }
        }
        assertEquals("calcを全画面にしました", builder2(f, yes = true, asked = mutableListOf()).run(Request.Exit(null)))
    }

    @Test fun exitEndsTheSplitThroughTheTaskShownNotAStaleOne() = runBlocking {
        // Device, integrate 1e896d0: Settings 48283 joined the right stage over Maps 48282 (still listed there).
        // exitSplitScreen of the stale 48282 did nothing, yet 「2画面をやめて」 was reported done.
        class Stale(val works: Boolean) : LayoutShell {
            val calls = mutableListOf<String>()
            var stack = "RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0\n" +
                "  taskId=48281: com.android.chrome/.M bounds=$left userId=0 visible=true\n" +
                "  taskId=48283: com.android.settings/.S bounds=$right userId=0 visible=true\n" +
                "  taskId=48282: com.google.android.apps.maps/.M bounds=$right userId=0 visible=true\n"
            override fun ready() = true
            override fun stackList() = stack
            override fun start(pkg: String, popup: Boolean) = true
            override fun toSideStage(taskId: Int, position: Int) = true
            override fun exitSplit(taskId: Int): Boolean {
                calls += "exit $taskId"
                if (works && taskId != 48282) stack = "RootTask id=4 bounds=[0,0][1856,2160] displayId=0 userId=0\n" +
                    "  taskId=$taskId: x.y/.M bounds=$full userId=0 visible=true\n"
                return true
            }
        }
        assertTrue(Layouts.isSplit(Layouts.shown(Stale(true).stack), screen)) // two tasks in one stage: still a split
        val ok = Stale(works = true)
        assertEquals("全画面に戻しました", builder2(ok, yes = true, asked = mutableListOf()).run(Request.Exit(null)))
        assertEquals(listOf("exit 48283"), ok.calls) // the newest task of the stage, never the stale Maps task
        val kept = Stale(works = true)
        builder2(kept, yes = true, asked = mutableListOf()).run(Request.Exit("com.android.chrome"))
        assertEquals(listOf("exit 48281"), kept.calls)
        // Nothing changed: said as failed, never "done".
        val stuck = Stale(works = false)
        assertEquals("2画面を終われませんでした", builder2(stuck, yes = true, asked = mutableListOf()).run(Request.Exit(null)))
        assertTrue("exit 48282" !in stuck.calls, stuck.calls.toString())
    }

    @Test fun theSettingsTaskShownIsTheOneMovedNotAnOlderOne() = runBlocking {
        // 「Chromeと設定を2画面で開いて」: an older Settings task (not shown) is listed above the one just started.
        val f = Fake(splittable = setOf("com.android.settings"))
        val s = object : LayoutShell by f {
            override fun stackList() = "RootTask id=900 bounds=[0,0][1856,2160] displayId=0 userId=0\n" +
                "  taskId=900: com.android.settings/.S bounds=$full userId=0 visible=false\n" + f.stackList()
            override fun toSideStage(taskId: Int, position: Int): Boolean =
                if (taskId == 900) { f.calls += "side 900 $position"; true } else f.toSideStage(taskId, position)
        }
        assertEquals("2画面にしました", builder2(s, yes = true, asked = mutableListOf()).run(
            Request.Split(listOf("com.android.chrome", "com.android.settings"), Arrangement.ANY)))
        assertTrue(f.calls.none { it.startsWith("side 900") }, f.calls.toString())
        assertTrue("side 101 1" in f.calls, f.calls.toString())
    }

    @Test fun aFailedSplitNeverLeavesOverlappingPopups() = runBlocking {
        // Device, 2026-12-18: Chrome and Settings both ended as freeform pop-ups ("panes overlap").
        val f = Fake(splittable = emptySet(), popupOk = setOf("a.maps", "b.yt"))
        assertEquals("そのままにしました", builder(f, answer = "やめて").run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY)))
        val shown = Layouts.shown(f.stackList())
        assertTrue(shown.none { Layouts.isPopup(listOf(it), it.pkg, screen) }, f.stackList())
        assertTrue(f.calls.any { it.startsWith("full ") }, f.calls.toString())
        // Asked for a pop-up instead: exactly one clean pop-up.
        val g = Fake(splittable = emptySet(), popupOk = setOf("a.maps", "b.yt"))
        builder(g, answer = "ポップアップで").run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY))
        assertEquals(1, Layouts.shown(g.stackList()).count { Layouts.isPopup(listOf(it), it.pkg, screen) }, g.stackList())
    }

    private fun builderIn(lang: dev.contralto.core.i18n.Lang, f: Fake, answer: String? = null, yes: Boolean = true, asked: MutableList<String>) =
        LayoutBuilder(f, { screen }, { q -> asked += q; answer }, { q -> asked += q; yes }, { it.substringAfterLast('.') }, pause = {}, lang = { lang })

    @Test fun englishAndChineseCommandsGetTheirLanguage() = runBlocking {
        val en = dev.contralto.core.i18n.Lang.EN
        val asked = mutableListOf<String>()
        val f = Fake(splittable = setOf("a.maps", "b.yt"), popupOk = setOf("c.calc"))
        val s = builderIn(en, f, asked = asked).run(Request.Split(listOf("a.maps", "b.yt", "c.calc"), Arrangement.ANY))
        assertEquals(listOf("I can't make three panes automatically. Put maps and yt side by side and open calc as a pop-up?"), asked)
        assertEquals("Split screen is ready Opened calc as a pop-up", s) // the "split done" prefix check works in English
        val g = Fake(splittable = emptySet())
        val asked2 = mutableListOf<String>()
        val t = builderIn(en, g, answer = "full screen", asked = asked2).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY))
        assertEquals(listOf(dev.contralto.core.i18n.ModeMessages.En.notSplittable), asked2)
        assertTrue(t.startsWith("Opened") && t.endsWith("full screen"), t)
        val zh = dev.contralto.core.i18n.Lang.ZH
        val h = Fake(splittable = setOf("a.maps", "b.yt"))
        builderIn(zh, h, asked = mutableListOf()).run(Request.Split(listOf("a.maps", "b.yt"), Arrangement.ANY))
        assertEquals("已恢复全屏", builderIn(zh, h, asked = mutableListOf()).run(Request.Exit("b.yt")))
        assertEquals("现在不是分屏", builderIn(zh, h, asked = mutableListOf()).run(Request.Exit(null)))
    }
}
