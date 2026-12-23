package dev.contralto.core.rules

import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.ValueGrounding.How
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ValueGroundingTest {
    private fun screen(vararg texts: String) = ScreenSnapshot("com.example", "com.example.Main", 1000, 2000,
        listOf(UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000))) +
            texts.mapIndexed { i, t -> UiNode(i + 1, 0, text = t, bounds = Bounds(0, 100 * i, 1000, 100 * i + 90)) })

    @Test fun exactValueIsVerified() {
        val r = ValueGrounding.ground("AB-C1234", screen("型番", "AB-C1234"))
        assertEquals(How.EXACT, r.how); assertEquals("AB-C1234", r.value); assertFalse(r.unverified)
        assertEquals(How.EXACT, ValueGrounding.ground("C1234", screen("型番 AB-C1234")).how) // inside a longer text
    }

    @Test fun oneCharacterOffSnapsToTheScreen() {
        val s = screen("型番", "AB-C123X", "シリアル番号", "R5XY0000")
        assertEquals(ValueGrounding.Result("AB-C123X", How.SNAPPED), ValueGrounding.ground("AB-C1234", s))
        // A dropped or added character, and a value inside a longer row text (whole tokens only).
        assertEquals("AB-C123X", ValueGrounding.ground("AB-C123", s).value)
        assertEquals("Version 9.5", ValueGrounding.ground("Version 9.6", screen("Software Version 9.5 build")).value)
    }

    @Test fun neverInventsText() {
        val r = ValueGrounding.ground("ZZ-9999", screen("型番", "AB-C1234"))
        assertEquals(How.UNMATCHED, r.how); assertEquals("ZZ-9999", r.value); assertTrue(r.unverified)
        // Not a partial token: "C123X" inside "AB-C123X" is not offered for "C1234".
        assertEquals(How.UNMATCHED, ValueGrounding.ground("C1234", screen("AB-C123X")).how)
    }

    @Test fun twoCandidatesKeepTheBrainsValueUnverified() {
        val s = screen("AB-C1230", "AB-C1239")
        val r = ValueGrounding.ground("AB-C1234", s)
        assertEquals(How.UNVERIFIED, r.how); assertEquals("AB-C1234", r.value)
        // ...unless one comes from the node the brain was reading.
        assertEquals("AB-C1239", ValueGrounding.ground("AB-C1234", s, preferNodeIds = setOf(2)).value)
    }

    @Test fun shortValuesAreNeverChanged() {
        val r = ValueGrounding.ground("17", screen("バージョン", "18"))
        assertEquals(How.TOO_SHORT, r.how); assertEquals("17", r.value)
    }

    @Test fun editDistance() {
        assertTrue(ValueGrounding.withinOneEdit("abcd", "abxd"))
        assertTrue(ValueGrounding.withinOneEdit("abcd", "abd"))
        assertTrue(ValueGrounding.withinOneEdit("abcd", "abcde"))
        assertFalse(ValueGrounding.withinOneEdit("abcd", "axyd"))
        assertFalse(ValueGrounding.withinOneEdit("abcd", "ab"))
    }
}
