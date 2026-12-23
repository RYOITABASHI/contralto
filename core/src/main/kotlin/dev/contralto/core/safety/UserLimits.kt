package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.rules.CommandText

/**
 * Limits the user put in the command itself (「確定はしないで」, "don't send"). Applied to every brain action
 * deterministically: a model (or a plan) that forgets the limit cannot break it.
 */
object UserLimits {
    private val NO_SUBMIT = Regex(
        "(?:確定|送信|保存|決定|検索|エンター|enter)\\s*(?:は|を|も)?\\s*(?:しないで|しない|せずに|せず|しなくて|なしで|不要|禁止)|" +
            "(?:押さないで|押さずに)|" +
            "\\b(?:don'?t|do not|never|without)\\s+(?:submit|send|save|press enter|hit enter|search|(?:press|hit|tap)(?:ing)?\\s+(?:send|submit|save|search|go|enter))|" +
            "(?:不要|别|先别|不用|无需|请勿|切勿|不)\\s*(?:按|点击?)?\\s*(?:提交|发送|发出|保存|搜索|回车|确认|确定)",
        RegexOption.IGNORE_CASE,
    )

    /** The command says not to submit / send / save. */
    fun forbidsSubmit(command: String): Boolean = NO_SUBMIT.containsMatchIn(CommandText.nfkc(command))

    /** [action] within the limits of [command]: Enter is dropped from typing when the user said not to submit. */
    fun apply(action: Action, command: String): Action =
        if (action is Action.TypeText && action.submit && forbidsSubmit(command)) action.copy(submit = false) else action
}
