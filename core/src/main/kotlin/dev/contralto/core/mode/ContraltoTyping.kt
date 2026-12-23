package dev.contralto.core.mode

import dev.contralto.core.Bounds

/**
 * Keeping the soft keyboard down while Contralto itself types (it flashed up over the other pane, 2026-12-18). In order:
 * 1. no typing at all where a rule knows the app (deep links / intents: google.navigation, VIEW urls) — elsewhere;
 * 2. ACTION_SET_TEXT without clicking or focusing the field, then ACTION_IME_ENTER (a TextView only takes IME_ENTER
 *    while focused, so focus is the fallback, not the first step);
 * 3. the keyboard's show mode HIDDEN while Contralto types, restored right after — never while the owner's keyboard is up
 *    for another window.
 */
object ContraltoTyping {
    enum class Step { FOCUS, SET_TEXT, IME_ENTER }

    /**
     * The attempts in order. [editModeFirst]: the field ignores IME_ENTER (and may reset its text on focus) until it is
     * in edit mode — Chrome's address bar — so it is focused before the text is set. Otherwise the text is set unfocused,
     * and [Step.FOCUS] + [Step.IME_ENTER] again only if the unfocused IME_ENTER fails.
     */
    fun steps(submit: Boolean, focused: Boolean, editModeFirst: Boolean): List<Step> = when {
        !submit -> listOf(Step.SET_TEXT)
        focused -> listOf(Step.SET_TEXT, Step.IME_ENTER)
        editModeFirst -> listOf(Step.FOCUS, Step.SET_TEXT, Step.IME_ENTER)
        else -> listOf(Step.SET_TEXT, Step.IME_ENTER, Step.FOCUS, Step.IME_ENTER)
    }

    /**
     * Input focus Contralto gave a field (by typing into it or clicking it) is cleared again, or the app restores the field —
     * and the keyboard — whenever its window is focused later (Settings' search field came back with its keyboard on
     * each split rebuild, 2026-12-18). Right after a submit (the input is done) unless the next step types into the
     * same field; everything else at the end of the command.
     */
    fun clearFocusNow(submitted: Boolean, nextTypesHere: Boolean = false): Boolean = submitted && !nextTypesHere

    /** At the end of a command: clear a field Contralto focused if it still has input focus (never one Contralto did not touch). */
    fun clearAtEnd(focusedByContralto: Boolean, stillFocused: Boolean): Boolean = focusedByContralto && stillFocused

    /**
     * May Contralto set the keyboard's show mode to HIDDEN while typing into [targetWindowId]? Not when a keyboard is up for
     * a window that is neither the target nor one Contralto typed into (the owner is typing there).
     */
    fun mayHideKeyboard(ime: Bounds?, focusedWindowId: Int?, targetWindowId: Int, contraltoTyped: Set<Int> = emptySet()): Boolean =
        ime == null || ime.width <= 0 || ime.height <= 0 || focusedWindowId == null ||
            focusedWindowId == targetWindowId || focusedWindowId in contraltoTyped
}
