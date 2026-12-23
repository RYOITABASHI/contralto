package dev.contralto.core.mode

/**
 * The owner's 「保護するアプリ」 setting (Panes.protectedApps): package names Contralto never operates in, never replaces
 * and never rebuilds a split around. Empty on a fresh install.
 *
 * Before this was a setting, one app was always protected (the assistant app the owner watches Contralto from). An install
 * that already has data keeps that behaviour: on first read the setting is created from [LEGACY], once.
 */
object ProtectedApps {
    /** What earlier versions always protected; only ever copied into an existing install's setting by [migrate]. */
    val LEGACY = setOf("com.anthropic.claude")

    /** "a.b, c.d\n e.f" → the package names (invalid entries dropped). */
    fun parse(text: String?): Set<String> =
        text.orEmpty().split(',', ' ', '\n', '\t', ';').map { it.trim() }
            .filter { it.matches(Regex("""[A-Za-z][\w]*(\.[A-Za-z_][\w]*)+""")) }.toSet()

    fun format(apps: Set<String>): String = apps.sorted().joinToString(",")

    /**
     * The value to store when the setting does not exist yet ([stored] null): the legacy set for an install with
     * earlier data ([priorData]), else empty. Null when it already exists (nothing to migrate).
     */
    fun migrate(stored: String?, priorData: Boolean): String? =
        if (stored != null) null else if (priorData) format(LEGACY) else ""
}
