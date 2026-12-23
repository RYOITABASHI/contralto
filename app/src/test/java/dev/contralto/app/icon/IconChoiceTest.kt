package dev.contralto.app.icon

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class IconChoiceTest {
    private class MapStore : KeyValueStore {
        val map = mutableMapOf<String, String>()
        override fun getString(key: String) = map[key]
        override fun putString(key: String, value: String) { map[key] = value }
    }

    @Test fun twelveDistinctAliasesExactlyOneWanted() {
        assertEquals(12, LauncherAliases.all.size)
        assertEquals(12, LauncherAliases.all.map(LauncherAliases::className).toSet().size)
        for (c in LauncherAliases.all) {
            val want = LauncherAliases.wanted(c)
            assertEquals(12, want.size)
            assertEquals(listOf(LauncherAliases.className(c)), want.filterValues { it }.keys.toList())
        }
        assertEquals("dev.contralto.app.LauncherCNight", LauncherAliases.className(IconChoice.DEFAULT))
        assertEquals("dev.contralto.app.LauncherBGlass", LauncherAliases.className(IconChoice(Glyph.B, Colorway.GLASS)))
    }

    @Test fun untouchedComponentsFollowTheManifestDefault() {
        val fresh = { _: String -> LauncherAliases.STATE_DEFAULT }
        // A fresh install already shows C / night: nothing to change.
        assertEquals(emptyList(), LauncherAliases.changes(IconChoice.DEFAULT, fresh))
        // Another choice: enable it first, then disable the default (never zero launcher entries in between).
        val ch = LauncherAliases.changes(IconChoice(Glyph.A, Colorway.IVORY), fresh)
        assertEquals(listOf("dev.contralto.app.LauncherAIvory" to true, "dev.contralto.app.LauncherCNight" to false), ch)
    }

    /** Disabling the alias the task was opened from closes the task: only after the last screen has stopped. */
    @Test fun theLauncherIconChangesOnlyAfterTheOwnerLeft() {
        val s = dev.contralto.app.ui.StartedScreens()
        s.started(); s.started() // settings, then the icon screen on top: the lower one stops after
        assertFalse(s.stopped(changing = false))
        assertFalse(s.stopped(changing = true)) // rotated or unfolded
        s.started()
        assertTrue(s.stopped(changing = false))
        val callers = File("src/main/java").walk().filter { it.extension == "kt" && Regex("LauncherIcons\\.(sync|apply)").containsMatchIn(it.readText()) }
        assertEquals(listOf("Ui.kt"), callers.map { it.name }.toList())
    }

    @Test fun switchingBackDisablesOnlyWhatIsOn() {
        val states = mutableMapOf("dev.contralto.app.LauncherAIvory" to LauncherAliases.STATE_ENABLED,
            "dev.contralto.app.LauncherCNight" to LauncherAliases.STATE_DISABLED)
        val ch = LauncherAliases.changes(IconChoice.DEFAULT) { states[it] ?: LauncherAliases.STATE_DEFAULT }
        assertEquals(listOf("dev.contralto.app.LauncherCNight" to true, "dev.contralto.app.LauncherAIvory" to false), ch)
        // Applying the result leaves nothing to do.
        ch.forEach { (n, on) -> states[n] = if (on) LauncherAliases.STATE_ENABLED else LauncherAliases.STATE_DISABLED }
        assertEquals(emptyList(), LauncherAliases.changes(IconChoice.DEFAULT) { states[it] ?: LauncherAliases.STATE_DEFAULT })
    }

    /** The manifest declares the same 12 aliases, only C / night enabled, each a MAIN / LAUNCHER entry of MainActivity. */
    @Test fun manifestMatchesTheAliases() {
        val manifest = File("src/main/AndroidManifest.xml").readText()
        val aliases = Regex("""<activity-alias(.*?)</activity-alias>""", RegexOption.DOT_MATCHES_ALL).findAll(manifest).map { it.groupValues[1] }.toList()
        assertEquals(12, aliases.size)
        val names = aliases.map { Regex("""android:name="\.(\w+)"""").find(it)!!.groupValues[1] }
        assertEquals(LauncherAliases.all.map { LauncherAliases.className(it).removePrefix("dev.contralto.app.") }.sorted(), names.sorted())
        for (a in aliases) {
            assertTrue(a.contains("""android:targetActivity=".MainActivity""""), a)
            assertTrue(a.contains("android.intent.category.LAUNCHER"), a)
        }
        val enabled = aliases.filter { it.contains("""android:enabled="true"""") }
        assertEquals(1, enabled.size)
        assertTrue(enabled.single().contains(""".LauncherCNight""""))
        // MainActivity itself has no launcher entry any more, but keeps the tile's long-press filter.
        val main = Regex("""<activity\s+android:name="\.MainActivity"(.*?)</activity>""", RegexOption.DOT_MATCHES_ALL).find(manifest)!!.groupValues[1]
        assertFalse(main.contains("android.intent.category.LAUNCHER"))
        assertTrue(main.contains("QS_TILE_PREFERENCES"))
    }

    @Test fun everyAliasIconExists() {
        for (c in LauncherAliases.all) {
            val name = "ic_launcher_${c.glyph.name.lowercase()}_${c.colorway.name.lowercase()}"
            assertTrue(File("src/main/res/mipmap-anydpi-v26/$name.xml").isFile, name)
        }
    }

    @Test fun settingsDefaultsAndPersistence() {
        val store = MapStore()
        val s = IconSettings(store)
        assertEquals(IconChoice.DEFAULT, s.choice)
        assertEquals(FloatAlpha.FULL, s.floatAlpha)
        assertFalse(s.floating)
        assertEquals(Edge.RIGHT, s.edge)
        assertEquals(IconSettings.DEFAULT_Y, s.yFraction)

        s.choice = IconChoice(Glyph.B, Colorway.BRASS)
        s.floatAlpha = FloatAlpha.LOW
        s.floating = true
        s.edge = Edge.LEFT
        s.yFraction = 0.25f
        val again = IconSettings(store) // a new instance reads what was saved
        assertEquals(IconChoice(Glyph.B, Colorway.BRASS), again.choice)
        assertEquals(FloatAlpha.LOW, again.floatAlpha)
        assertEquals(0.5f, again.floatAlpha.value)
        assertTrue(again.floating)
        assertEquals(Edge.LEFT, again.edge)
        assertEquals(0.25f, again.yFraction)
    }

    @Test fun unknownOrBrokenValuesReadAsDefaults() {
        val store = MapStore()
        store.map.putAll(mapOf("glyph" to "Z", "colorway" to "", "floatAlpha" to "x", "edge" to "TOP", "y" to "NaN", "floating" to "yes"))
        val s = IconSettings(store)
        assertEquals(IconChoice.DEFAULT, s.choice)
        assertEquals(FloatAlpha.FULL, s.floatAlpha)
        assertEquals(Edge.RIGHT, s.edge)
        assertEquals(IconSettings.DEFAULT_Y, s.yFraction)
        assertFalse(s.floating)
        store.map["y"] = "7"
        assertEquals(1f, s.yFraction)
    }

    @Test fun floatingButtonSnapsToTheNearerEdge() {
        assertEquals(Edge.LEFT, FloatingPlacement.edgeFor(100, 1080))
        assertEquals(Edge.RIGHT, FloatingPlacement.edgeFor(600, 1080))
        assertEquals(16, FloatingPlacement.x(Edge.LEFT, 1080, 156, 16))
        assertEquals(1080 - 156 - 16, FloatingPlacement.x(Edge.RIGHT, 1080, 156, 16))
        // y stays inside the usable area and round-trips through the stored fraction.
        assertEquals(100, FloatingPlacement.y(0f, 100, 2000, 156))
        assertEquals(2000 - 156, FloatingPlacement.y(1f, 100, 2000, 156))
        val y = FloatingPlacement.y(0.4f, 100, 2000, 156)
        assertEquals(0.4f, FloatingPlacement.fraction(y, 100, 2000, 156), 0.01f)
        assertEquals(0f, FloatingPlacement.fraction(0, 100, 2000, 156))
    }
}
