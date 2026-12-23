package dev.contralto.app

import java.io.File
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MetricsRotationTest {
    private fun dir() = Files.createTempDirectory("contralto-metrics").toFile().apply { deleteOnExit() }

    @Test fun appendsUntilTheCapThenRotatesKeepingOnePreviousFile() {
        val d = dir(); val f = File(d, "metrics.jsonl"); val old = File(d, "metrics.jsonl.1")
        val line = "x".repeat(9) // 10 bytes with the newline
        repeat(10) { Metrics.append(f, line, maxBytes = 100) }
        assertEquals(100, f.length()); assertFalse(old.exists())
        Metrics.append(f, line, maxBytes = 100) // would pass the cap: rotate first
        assertEquals(100, old.length()); assertEquals(10, f.length())
        repeat(10) { Metrics.append(f, "y".repeat(9), maxBytes = 100) } // fills and rotates again
        assertTrue(old.readText().startsWith("x")) // the older .1 was replaced by the newer full file
        assertEquals(setOf("metrics.jsonl", "metrics.jsonl.1"), d.list()!!.toSet()) // never more than two files
        assertTrue(f.length() + old.length() <= 200)
    }

    @Test fun aLineLargerThanTheCapStillGoesIntoAFreshFile() {
        val d = dir(); val f = File(d, "metrics.jsonl")
        Metrics.append(f, "a", maxBytes = 10)
        Metrics.append(f, "b".repeat(30), maxBytes = 10)
        assertEquals("b".repeat(30) + "\n", f.readText())
        assertEquals("a\n", File(d, "metrics.jsonl.1").readText())
    }

    @Test fun defaultCapIsFiveMegabytes() = assertEquals(5L * 1024 * 1024, Metrics.MAX_BYTES)
}
