package dev.contralto.core.mode

import dev.contralto.core.Bounds
import dev.contralto.core.mode.ContraltoTyping.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ContraltoTypingTest {
    @Test fun setTextBeforeAnyFocus() {
        assertEquals(listOf(Step.SET_TEXT), ContraltoTyping.steps(submit = false, focused = false, editModeFirst = false))
        assertEquals(listOf(Step.SET_TEXT, Step.IME_ENTER, Step.FOCUS, Step.IME_ENTER), ContraltoTyping.steps(true, false, false))
        assertEquals(listOf(Step.SET_TEXT, Step.IME_ENTER), ContraltoTyping.steps(true, true, false))
        assertEquals(listOf(Step.FOCUS, Step.SET_TEXT, Step.IME_ENTER), ContraltoTyping.steps(true, false, editModeFirst = true))
    }

    @Test fun neverHidesTheOwnersKeyboard() {
        val ime = Bounds(0, 1332, 1856, 2160)
        assertTrue(ContraltoTyping.mayHideKeyboard(null, 7, 5))                    // no keyboard up
        assertTrue(ContraltoTyping.mayHideKeyboard(ime, 5, 5))                     // up for Contralto's target
        assertTrue(ContraltoTyping.mayHideKeyboard(ime, 9, 5, contraltoTyped = setOf(9))) // left over from Contralto's typing
        assertFalse(ContraltoTyping.mayHideKeyboard(ime, 7, 5))                    // the owner types in the other pane
    }

    @Test fun focusContraltoGaveIsTakenBack() {
        assertTrue(ContraltoTyping.clearFocusNow(submitted = true))
        assertFalse(ContraltoTyping.clearFocusNow(submitted = true, nextTypesHere = true))
        assertFalse(ContraltoTyping.clearFocusNow(submitted = false))          // kept until the command ends
        assertTrue(ContraltoTyping.clearAtEnd(focusedByContralto = true, stillFocused = true))
        assertFalse(ContraltoTyping.clearAtEnd(focusedByContralto = false, stillFocused = true)) // the owner's field
        assertFalse(ContraltoTyping.clearAtEnd(focusedByContralto = true, stillFocused = false))
    }
}
