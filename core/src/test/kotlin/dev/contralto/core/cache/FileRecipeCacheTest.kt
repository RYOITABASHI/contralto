package dev.contralto.core.cache

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.Direction
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.rules.S1Fixtures
import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class FileRecipeCacheTest {
    private fun tmpFile(): File = Files.createTempDirectory("contralto-s1-cache").toFile().resolve("recipes.json")
    private val settings = S1Fixtures.settings
    private val calc = S1Fixtures.calculator

    /** Same structure, shifted ids (e.g. a notification view inserted at the front) and changed summary text. */
    private fun shifted(s: ScreenSnapshot, by: Int = 3): ScreenSnapshot {
        val extra = (0 until by).map { i ->
            dev.contralto.core.UiNode(i, -1, className = "android.view.View", bounds = Bounds(0, 0, 1, 1), visibleToUser = false)
        }
        val moved = s.nodes.map { n ->
            n.copy(id = n.id + by, parentId = if (n.parentId >= 0) n.parentId + by else -1,
                text = if (n.resourceId == "android:id/summary") "OtherNetwork" else n.text)
        }
        return s.copy(nodes = extra + moved)
    }

    @Test fun signatureIgnoresTextAndListLength() {
        val sig = ScreenSignature.of(settings)
        assertEquals(sig, ScreenSignature.of(shifted(settings)))
        assertTrue(sig.startsWith("com.android.settings|"))
        assertNotEquals(sig, ScreenSignature.of(calc))
        assertNotEquals(sig, ScreenSignature.of(settings.copy(activityName = "Other")))
        // Duplicate rows of the same kind don't change the signature
        val dup = settings.copy(nodes = settings.nodes + settings.nodes.filter { it.clickable }.map { it.copy(id = it.id + 1000) })
        assertEquals(sig, ScreenSignature.of(dup))
    }

    @Test fun recordsAndReResolvesClickAcrossSnapshots() {
        val c = FileRecipeCache(tmpFile())
        val wifiRow = settings.nodes.first { it.text == "Wi-Fi" }.let { t ->
            var n = t; while (!n.clickable) n = settings.nodes[n.parentId]; n
        }
        c.record("Wi-Fiの詳細を見る", settings, listOf(Action.ClickNode(wifiRow.id), Action.Done("ok")))
        assertEquals(listOf<Action>(Action.ClickNode(wifiRow.id)), c.lookup("Wi-Fiの詳細を見る", settings))

        val s2 = shifted(settings)
        val got = c.lookup("えーと、Wi-Fiの詳細を見る。", s2)!!
        assertEquals(listOf<Action>(Action.ClickNode(wifiRow.id + 3)), got)
    }

    @Test fun resourceIdSelectorSurvivesTextChange() {
        val c = FileRecipeCache(null)
        val seven = calc.nodes.first { it.resourceId?.endsWith("btn_07") == true }
        c.record("7押して", calc, listOf(Action.ClickNode(seven.id)))
        val relabeled = calc.copy(nodes = calc.nodes.map { if (it.id == seven.id) it.copy(text = "七") else it })
        assertEquals(listOf<Action>(Action.ClickNode(seven.id)), c.lookup("7押して", relabeled))
    }

    @Test fun missesWhenSelectorNoLongerUnique() {
        val c = FileRecipeCache(null)
        val b = S1Fixtures.Builder()
        val ok = b.add(text = "OK", rid = "x:id/ok", cls = "android.widget.Button", clickable = true)
        val s = b.build()
        c.record("OK押して", s, listOf(Action.ClickNode(ok)))
        assertEquals(listOf<Action>(Action.ClickNode(ok)), c.lookup("OK押して", s))
        // Second identical button: same signature (set of class+rid), but no longer unique.
        val b2 = S1Fixtures.Builder()
        b2.add(text = "OK", rid = "x:id/ok", cls = "android.widget.Button", clickable = true)
        b2.add(text = "OK", rid = "x:id/ok", cls = "android.widget.Button", clickable = true)
        assertNull(c.lookup("OK押して", b2.build()))
        // Gone entirely
        val b3 = S1Fixtures.Builder(); b3.add(text = "Cancel", rid = "x:id/ok", cls = "android.widget.Button", clickable = true)
        b3.add(text = "x", rid = "x:id/ok", cls = "android.widget.Button", clickable = false)
        assertNull(c.lookup("OK押して", b3.build()))
    }

    @Test fun relativePositionPinsIdenticalNodes() {
        val b = S1Fixtures.Builder()
        b.add(desc = "いいね", rid = "x:id/like", cls = "android.widget.ImageButton", clickable = true)
        val second = b.add(desc = "いいね", rid = "x:id/like", cls = "android.widget.ImageButton", clickable = true)
        val s = b.build()
        val c = FileRecipeCache(null)
        c.record("2つ目のいいね", s, listOf(Action.ClickNode(second)))
        assertEquals(listOf<Action>(Action.ClickNode(second)), c.lookup("2つ目のいいね", s))
        // A third one appears → position is no longer trustworthy
        val b2 = S1Fixtures.Builder()
        repeat(3) { b2.add(desc = "いいね", rid = "x:id/like", cls = "android.widget.ImageButton", clickable = true) }
        assertNull(c.lookup("2つ目のいいね", b2.build()))
    }

    @Test fun differentScreenOrCommandMisses() {
        val c = FileRecipeCache(null)
        c.record("戻って", settings, listOf(Action.Back))
        assertEquals(listOf<Action>(Action.Back), c.lookup("戻って", settings))
        assertNull(c.lookup("戻って", calc))
        assertNull(c.lookup("ホーム", settings))
        assertNull(c.lookup("戻って", settings.copy(secure = true)))
    }

    @Test fun literalAndPointStepsAndTypeAfterClick() {
        val c = FileRecipeCache(null)
        val edit = calc.nodes.first { it.editable }
        val actions = listOf(
            Action.TypeText(edit.id, "12"), Action.Tap(928, 1080), Action.TypeText(null, "3"),
            Action.Scroll(Direction.DOWN), Action.Back, Action.LaunchApp("com.android.settings"),
        )
        c.record("計算して", calc, actions)
        assertEquals(actions, c.lookup("計算して", calc))
        // Another screen size (folded vs unfolded) is another screen: no replay.
        assertNull(c.lookup("計算して", calc.copy(screenWidth = 928, screenHeight = 1080)))
    }

    @Test fun submitAndOpenUrlSurviveTheRoundTrip() {
        val f = tmpFile()
        val edit = calc.nodes.first { it.editable }
        FileRecipeCache(f).record("送って", calc, listOf(Action.TypeText(edit.id, "12", submit = true)))
        FileRecipeCache(f).record("開いて", calc, listOf(Action.OpenUrl("https://example.com", "com.android.chrome")))
        val c = FileRecipeCache(f) // reloaded from disk
        assertEquals(listOf<Action>(Action.TypeText(edit.id, "12", submit = true)), c.lookup("送って", calc))
        assertEquals(listOf<Action>(Action.OpenUrl("https://example.com", "com.android.chrome")), c.lookup("開いて", calc))
        // A submitted field navigates: a node step after it refers to a screen we never saw.
        c.record("x", calc, listOf(Action.TypeText(edit.id, "1", submit = true), Action.ClickNode(edit.id)))
        assertNull(c.lookup("x", calc))
    }

    @Test fun signatureIncludesScreenSize() {
        val unfolded = settings.copy(screenWidth = 1856, screenHeight = 2160)
        val folded = settings.copy(screenWidth = 904, screenHeight = 2316)
        assertNotEquals(ScreenSignature.of(unfolded), ScreenSignature.of(folded))
        assertTrue(ScreenSignature.of(unfolded).contains("|1856x2160|"))
        val c = FileRecipeCache(null)
        c.record("戻って", unfolded, listOf(Action.Back))
        assertNull(c.lookup("戻って", folded))
        assertEquals(listOf<Action>(Action.Back), c.lookup("戻って", unfolded))
    }

    @Test fun refusesUnverifiableSequences() {
        val c = FileRecipeCache(null)
        val wifi = settings.nodes.first { it.clickable }.id
        // node reference after a screen change refers to a snapshot we never saw
        c.record("a", settings, listOf(Action.LaunchApp("com.android.settings"), Action.ClickNode(wifi)))
        c.record("b", settings, listOf(Action.Answer("Wi-Fiはオンです")))
        c.record("c", settings, listOf(Action.Refuse("no")))
        c.record("d", settings, listOf(Action.Done()))
        c.record("e", settings, listOf(Action.ClickNode(99999)))
        c.record("f", settings, emptyList())
        c.record("g", settings, listOf(Action.Back, Action.Tap(1, 1)))
        assertEquals(0, c.size)
        for (k in "abcdefg".map { it.toString() }) assertNull(c.lookup(k, settings))
    }

    @Test fun persistsAcrossInstances() {
        val f = tmpFile()
        val c1 = FileRecipeCache(f)
        val seven = calc.nodes.first { it.resourceId?.endsWith("btn_07") == true }
        c1.record("7押して", calc, listOf(Action.ClickNode(seven.id)))
        c1.record("戻って", settings, listOf(Action.Back))
        assertTrue(c1.isPersistent)
        assertTrue(f.exists())
        val c2 = FileRecipeCache(f)
        assertEquals(2, c2.size)
        assertEquals(listOf<Action>(Action.ClickNode(seven.id)), c2.lookup("7押して", calc))
        assertEquals(listOf<Action>(Action.Back), c2.lookup("戻って", settings))
    }

    @Test fun corruptFileStartsEmpty() {
        val f = tmpFile(); f.parentFile.mkdirs(); f.writeText("{not json")
        val c = FileRecipeCache(f)
        assertEquals(0, c.size)
        c.record("戻って", settings, listOf(Action.Back))
        assertEquals(1, FileRecipeCache(f).size)
    }

    @Test fun unwritableFileFallsBackToMemory() {
        val notADir = Files.createTempFile("contralto-s1-ro", ".txt").toFile()
        val c = FileRecipeCache(File(notADir, "recipes.json")) // parent is a regular file: cannot be written
        c.record("戻って", settings, listOf(Action.Back))
        assertFalse(c.isPersistent)
        assertEquals(listOf<Action>(Action.Back), c.lookup("戻って", settings))
    }

    @Test fun lruEvictsLeastRecentlyUsed() {
        val f = tmpFile()
        var t = 0L
        val c = FileRecipeCache(f, maxEntries = 3, clock = { ++t })
        c.record("a", settings, listOf(Action.Back))
        c.record("b", settings, listOf(Action.Back))
        c.record("c", settings, listOf(Action.Back))
        assertEquals(listOf<Action>(Action.Back), c.lookup("a", settings)) // a is now most recent
        c.record("d", settings, listOf(Action.Back))
        assertEquals(3, c.size)
        assertNull(c.lookup("b", settings))
        assertEquals(listOf<Action>(Action.Back), c.lookup("a", settings))
        c.record("e", settings, listOf(Action.Home))
        val reloaded = FileRecipeCache(f, maxEntries = 3)
        assertEquals(3, reloaded.size)
        assertNull(reloaded.lookup("b", settings))
    }

    @Test fun forgetAndClear() {
        val c = FileRecipeCache(tmpFile())
        c.record("戻って", settings, listOf(Action.Back))
        c.forget("戻って", settings)
        assertNull(c.lookup("戻って", settings))
        c.record("戻って", settings, listOf(Action.Back))
        c.clear()
        assertEquals(0, c.size)
    }

    @Test fun threadSafe() {
        val c = FileRecipeCache(tmpFile(), maxEntries = 50)
        val pool = Executors.newFixedThreadPool(8)
        repeat(400) { i ->
            pool.submit {
                c.record("cmd ${i % 80}", settings, listOf(Action.Back))
                c.lookup("cmd ${(i * 7) % 80}", settings)
            }
        }
        pool.shutdown()
        assertTrue(pool.awaitTermination(30, TimeUnit.SECONDS))
        assertEquals(50, c.size)
    }

    @Test fun lookupIsFastOnBigScreen() {
        val s = S1Fixtures.bigScreen(500)
        val c = FileRecipeCache(null)
        c.record("設定押して", s, listOf(Action.ClickNode(s.nodes.last().id)))
        repeat(300) { c.lookup("設定押して", s) }
        val t0 = System.nanoTime()
        repeat(200) { assertEquals(listOf<Action>(Action.ClickNode(s.nodes.last().id)), c.lookup("設定押して", s)) }
        val avg = (System.nanoTime() - t0) / 200 / 1e6
        println("FileRecipeCache lookup 500 nodes: avg=%.3f ms".format(avg))
        assertTrue(avg < 20.0)
    }
}
