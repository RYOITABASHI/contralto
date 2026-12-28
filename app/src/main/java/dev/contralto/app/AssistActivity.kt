package dev.contralto.app

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.provider.Settings

/**
 * Called when the owner holds the power button (or uses another way to call the assistant) and has chosen Contralto as the digital
 * assistant. Like the tile: starts listening, or stops what is running. It shows nothing, so the app in front stays there.
 */
class AssistActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val svc = ContraltoAccessibilityService.instance
        // Without the accessibility service nothing can listen: Contralto's screen says so and leads to the switch.
        if (svc != null) svc.toggleListening()
        else startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        finish() // before onResume, as Theme.NoDisplay demands
    }

    companion object {
        fun chosen(c: Context): Boolean = c.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_ASSISTANT) == true

        /** The system page where the digital assistant is chosen; an app cannot ask for this role in a dialog. */
        fun openChoice(a: Activity) {
            for (page in listOf(Settings.ACTION_VOICE_INPUT_SETTINGS, Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS, Settings.ACTION_SETTINGS)) {
                try { a.startActivity(Intent(page)); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
            }
        }
    }
}
