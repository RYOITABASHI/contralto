package dev.contralto.core.cache

import kotlin.test.Test
import kotlin.test.assertEquals

class RecipePathTest {
    @Test fun straightRunIsKept() {
        assertEquals(listOf(0, 1, 2), RecipePath.direct(listOf("A", "B", "C"), "D"))
    }

    @Test fun detourThroughAStalePageIsCut() {
        // A -click-> B -click(stale)-> C -back-> B -click-> D
        assertEquals(listOf(0, 3), RecipePath.direct(listOf("A", "B", "C", "B"), "D"))
    }

    @Test fun runThatEndsWhereItStartedKeepsNothing() {
        assertEquals(emptyList(), RecipePath.direct(listOf("A", "B"), "A"))
    }

    @Test fun repeatedScreenAtTheEndIsCut() {
        // A -> B -> C -> back -> B (end): only A -> B remains
        assertEquals(listOf(0), RecipePath.direct(listOf("A", "B", "C"), "B"))
    }
}
