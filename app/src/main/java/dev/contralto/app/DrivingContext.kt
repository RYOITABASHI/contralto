package dev.contralto.app

/** Set by the layout command when the safety rules refused it (the spoken text alone does not say so). */
object LayoutOutcome {
    @Volatile var blocked: Boolean = false
    /** An app the layout command named was not found (spoken as such, recorded as not_found, never ok). */
    @Volatile var notFound: Boolean = false

    /** [Layouts.Request.Unknown][dev.contralto.core.mode.Layouts.Request.Unknown]: what is said, and marks the outcome. */
    fun notFound(name: String, lang: dev.contralto.core.i18n.Lang): String {
        notFound = true
        return dev.contralto.core.i18n.ModeMessages.of(lang).appNotFound(name)
    }
}

/** The running command and whether Maps was last seen navigating (for Driving.NavigationGuard / DrivingLimits). */
object DrivingContext {
    @Volatile var command: String? = null
    @Volatile var navigating: Boolean = false
    /** The owner said 「はい」 up front to the running navigation command (the final tap is not asked again). */
    @Volatile var confirmed: Boolean = false
    /** The destination Contralto last started navigation to (re-issued with avoid= for 「有料道路を避けて」). */
    @Volatile var destination: String? = null
}
