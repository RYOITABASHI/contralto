package dev.contralto.core.mode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ProtectedAppsTest {
    @Test fun freshInstallProtectsNothing() {
        assertEquals("", ProtectedApps.migrate(null, priorData = false))
        assertEquals(emptySet(), ProtectedApps.parse(""))
    }

    @Test fun existingInstallKeepsWhatWasAlwaysProtected() {
        assertEquals(ProtectedApps.LEGACY, ProtectedApps.parse(ProtectedApps.migrate(null, priorData = true)))
    }

    @Test fun migrationRunsOnce() {
        assertNull(ProtectedApps.migrate("", priorData = true)) // the owner cleared it: stays cleared
        assertNull(ProtectedApps.migrate("com.example.a", priorData = true))
    }

    @Test fun parseAndFormat() {
        assertEquals(setOf("com.example.a", "org.b_c.d"), ProtectedApps.parse(" com.example.a,\norg.b_c.d ; not-a-package , x"))
        assertEquals("com.example.a,org.b", ProtectedApps.format(setOf("org.b", "com.example.a")))
    }

    @Test fun nothingIsProtectedUnlessSet() {
        val pane = Panes.Pane(1, "com.example.protected", dev.contralto.core.Bounds(0, 0, 920, 2160))
        val saved = Panes.protectedApps
        try {
            Panes.protectedApps = emptySet()
            kotlin.test.assertFalse(Panes.isProtected(pane))
            Panes.protectedApps = setOf("com.example.protected")
            kotlin.test.assertTrue(Panes.isProtected(pane))
        } finally { Panes.protectedApps = saved }
    }
}
