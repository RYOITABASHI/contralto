package dev.contralto.app.voice

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class FocusOwnerTest {
    @Test fun onlyTheCurrentUtteranceReleasesFocus() {
        // contralto-1 is flushed by contralto-2: its onStop must not abandon contralto-2's focus.
        assertFalse(FocusOwner.releases(current = "contralto-2", ended = "contralto-1"))
        assertTrue(FocusOwner.releases(current = "contralto-2", ended = "contralto-2"))
        assertFalse(FocusOwner.releases(current = null, ended = "contralto-2"))
    }
}
