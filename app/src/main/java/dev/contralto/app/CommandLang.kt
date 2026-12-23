package dev.contralto.app

import dev.contralto.core.i18n.Lang

/**
 * The language of the command Contralto is running (or ran last). Set by the [Orchestrator] when a command starts; read by
 * the voice prompts that belong to that command (the yes/no confirmation, "which app?") so they ask and listen in
 * the language the user just spoke. One command runs at a time.
 */
object CommandLang {
    @Volatile var current: Lang = Lang.JA
}
