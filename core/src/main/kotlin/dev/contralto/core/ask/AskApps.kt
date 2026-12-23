package dev.contralto.core.ask

/** The mail and calendar apps the ask loop may read. Only one of each kind is ever opened: the chosen one. */
object AskApps {
    /** None of these has been tried on its real screens yet, except that the view structure follows public sources. */
    val MAIL = listOf(
        "com.google.android.gm", "com.readdle.spark", "com.microsoft.office.outlook", "com.samsung.android.email.provider",
        "net.thunderbird.android", "com.fsck.k9",
    )
    val CALENDAR = listOf("com.google.android.calendar", "com.samsung.android.calendar", "ws.xsoh.etar")

    /** The app to read: the owner's choice when it is installed; without a choice only when exactly one known app is. */
    fun pick(chosen: String?, installed: Collection<String>, known: List<String>): String? =
        if (!chosen.isNullOrBlank()) chosen.takeIf { it in installed } else known.filter { it in installed }.singleOrNull()
}
