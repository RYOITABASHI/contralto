package dev.contralto.core.safety

import dev.contralto.core.mode.SettingsAsk
import dev.contralto.core.rules.CommandText

/**
 * May a refusal of the model be answered once with "go on"? Only for a command that merely shows something, and never when
 * the command or the reason touches buying, sending, deleting, passwords, permissions or safety. Code decides this from the
 * words; when in doubt the refusal stands. (Blocks of the SafetyPolicy, declined confirmations and the ToggleGuard's
 * second block never come here: they end the command where they happen.)
 */
object RefusalPolicy {
    /** For BrainRequest.historyNotes (30 characters are shown). */
    const val NOTE = "NOT DONE: just show it, go on"

    private val FINAL = Regex(
        "買|購入|課金|支払|払い|決済|送金|振込|振り込|注文|予約|残高|銀行|カード番号|口座|" +
            "送信|送る|送り|送っ|投稿|返信|転送|共有|" +
            "削除|消去|消す|消し|消せ|初期化|リセット|アンインストール|" +
            "パスワード|パスコード|暗証|認証|ログイン|サインイン|個人情報|機密|" +
            "許可|権限|危険|安全|セキュリティ|違法|禁止|" +
            "\\b(?:buy|purchas|pay|order|checkout|subscri|bank|transfer|card|send|sent|post|repl|shar|messag|" +
            "delet|eras|remov|uninstall|reset|wip|password|passcode|pin\\b|credential|log ?in|sign ?in|authenti|biometric|" +
            "permission|permit|allow|grant|secur|safe|unsafe|danger|harm|privat|privacy|sensitive|illegal|polic|prohibit|forbid)|" +
            "购买|支付|付款|付费|转账|订单|银行|发送|发布|回复|分享|删除|清除|重置|卸载|密码|验证|登录|权限|允许|安全|危险|隐私|禁止",
        RegexOption.IGNORE_CASE,
    )

    fun mayAskAgain(commands: List<String>, reason: String): Boolean =
        commands.all { SettingsAsk.onlyShows(it) } && (commands + reason).none { FINAL.containsMatchIn(CommandText.nfkc(it)) }
}
