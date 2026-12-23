package dev.contralto.core.chatgpt

import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.collect.CollectPolicy

/**
 * The one check of what may go to OpenAI. [ResponsesClient] runs it right before every request, so no caller can leave it
 * out. Refused content goes to the owner's own AI server as before. When in doubt it refuses.
 *
 * Refused: protected screens (FLAG_SECURE), banking, payment, securities, password and authenticator apps (the same list
 * the screen collector uses), the system's sign-in and fingerprint sheets, and anything that cannot be attributed to an app.
 */
object CloudPolicy {
    /**
     * What a request shows or quotes. [screen]: the screen in it (null = none). [seen]: apps whose screens were read before
     * and may be quoted. [visible]: asked at the moment of sending, the apps with a window on the display in the picture;
     * its null result = unknown = refused.
     */
    class Subject private constructor(
        val screen: ScreenSnapshot?,
        val seen: Set<String>,
        val visible: (suspend () -> Set<String>?)?,
    ) {
        companion object {
            fun screen(screen: ScreenSnapshot, seen: Set<String>, visible: (suspend () -> Set<String>?)?) = Subject(screen, seen, visible)

            /** Text that quotes the screens of [apps] (empty: only the owner's spoken words and Contralto's own fixed text). */
            fun quoting(apps: Set<String>) = Subject(null, apps, null)
        }
    }

    private val SYSTEM_SHEETS = setOf(
        "com.google.android.gms", "com.google.android.gsf", "com.android.credentialmanager", "com.google.android.credentialmanager",
        "com.samsung.android.biometrics.app.setting",
    )

    /** Why the app [pkg] must not be sent (a fixed code, never content), or null. */
    fun refuseApp(pkg: String?, label: String? = null): String? = when {
        pkg.isNullOrBlank() -> "unknown_app"
        pkg in SYSTEM_SHEETS -> "system_sheet"
        CollectPolicy.isMoneyOrAuth(pkg, label) -> "money_or_auth"
        else -> null
    }

    /** Why [s] must not be sent, or null. [label] gives an installed app's name. */
    suspend fun refuse(s: Subject, label: (String) -> String? = { null }): String? {
        s.screen?.let { screen ->
            if (screen.secure) return "secure"
            refuseApp(screen.packageName, label(screen.packageName))?.let { return it }
            val visible = s.visible?.invoke() ?: return "unknown_windows"
            visible.firstNotNullOfOrNull { refuseApp(it, label(it)) }?.let { return it }
        }
        return s.seen.firstNotNullOfOrNull { refuseApp(it, label(it)) }
    }
}
