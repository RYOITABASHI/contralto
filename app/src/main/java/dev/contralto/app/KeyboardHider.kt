package dev.contralto.app

import android.accessibilityservice.AccessibilityService
import android.content.Context
import android.util.Log

/**
 * Keeps the soft keyboard down while Contralto types ([AccessibilityService.SoftKeyboardController] show mode HIDDEN), and
 * puts the previous mode back right after — in finally, on service destroy, and on the next connect if Contralto died while
 * it was hidden (a flag in prefs). Only used when the owner's keyboard is not up for another window
 * ([dev.contralto.core.mode.ContraltoTyping.mayHideKeyboard]).
 */
object KeyboardHider {
    private const val TAG = "contralto.kbd"
    private const val PREFS = "keyboard"
    private const val KEY = "hidden_by_contralto"
    @Volatile private var depth = 0

    fun <T> during(svc: AccessibilityService, hide: Boolean, block: () -> T): T {
        if (!hide || !hideNow(svc)) return block()
        try { return block() } finally { restore(svc) }
    }

    suspend fun <T> duringSuspend(svc: AccessibilityService, hide: Boolean, block: suspend () -> T): T {
        if (!hide || !hideNow(svc)) return block()
        try { return block() } finally { restore(svc) }
    }

    @Synchronized private fun hideNow(svc: AccessibilityService): Boolean = runCatching {
        val c = svc.softKeyboardController
        if (depth == 0) {
            if (c.showMode != AccessibilityService.SHOW_MODE_AUTO) return false  // someone else chose a mode: leave it
            svc.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(KEY, true).commit()
            if (!c.setShowMode(AccessibilityService.SHOW_MODE_HIDDEN)) { clearFlag(svc); return false }
            Log.i(TAG, "keyboard hidden while Contralto types")
        }
        depth++
        true
    }.getOrDefault(false)

    @Synchronized fun restore(svc: AccessibilityService) {
        if (depth > 0) depth--
        if (depth > 0) return
        runCatching { svc.softKeyboardController.setShowMode(AccessibilityService.SHOW_MODE_AUTO) }
        clearFlag(svc)
        Log.i(TAG, "keyboard mode restored")
    }

    /** On connect / destroy: undo a HIDDEN Contralto left behind (crash, kill). */
    @Synchronized fun recover(svc: AccessibilityService) {
        depth = 0
        if (!svc.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(KEY, false)) return
        runCatching { svc.softKeyboardController.setShowMode(AccessibilityService.SHOW_MODE_AUTO) }
        clearFlag(svc)
        Log.i(TAG, "keyboard mode restored after an interrupted command")
    }

    private fun clearFlag(svc: AccessibilityService) {
        svc.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).commit()
    }
}
