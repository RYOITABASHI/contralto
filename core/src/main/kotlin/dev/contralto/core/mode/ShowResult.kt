package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import java.text.Normalizer

/**
 * 「表で見せて」 / "Show me" / 「显示结果」: bring what the last background command left on the invisible display to the
 * owner's screen. Strict: the whole utterance must be the request, so 「地図を見せて」 or "show me the map" is a command.
 */
object ShowResult {
    /**
     * The recognizer drops or swaps the short particle after 「表」 and writes it in kana (「表見せて」, 「表を見せて」,
     * 「おもてでみせて」), so the particle is loose here; what is shown must still be nothing else than the result.
     */
    private val ja = Regex(
        "(?:じゃあ|では|それでは|はい)?" +
            "(?:(?:さっきの|今の|その|検索)*(?:結果|画面|やつ|の)(?:を|は)?|それを?|さっき|今)?" +
            "(?:(?:表|前|おもて|まえ|表側|表画面|メイン画面|画面|がめん)(?:で|に|へ|を|て|の方に|のほうに)?)?" +
            "(?:見せて|みせて|見して|みして|出して|だして|表示して|持ってきて|もってきて)(?:ください|下さい|くれる|もらえる|ほしい|ね|よ|よね)?",
    )
    /** These alone say nothing about what to show or where: 「出して」, 「表示して」, 「持ってきて」. */
    private val jaTooShort = Regex("(?:じゃあ|では|それでは|はい)?(?:出して|だして|表示して|持ってきて|もってきて)(?:ください|下さい|くれる|もらえる|ほしい|ね|よ|よね)?")
    private val en = Regex(
        "(?:please )?(?:show (?:me|it)(?: (?:the|that|your) results?| it)?(?: (?:on (?:the |my )?screen|in front))?" +
            "|show (?:me )?the results?|bring it (?:to the |to )?front|bring it (?:up|here))(?: please| now)?",
    )
    private val zh = Regex("(?:请)?(?:给我看看?(?:结果)?|让我看看(?:结果)?|(?:显示|打开)(?:一下)?结果|(?:在前台显示|显示在屏幕上|放到前台))(?:吧)?")

    fun asked(command: String, lang: Lang): Boolean {
        val s = Normalizer.normalize(command, Normalizer.Form.NFKC).lowercase().trim().trimEnd('.', '。', '!', '?', ',', '、')
        return when (lang) {
            Lang.JA -> s.filterNot { it.isWhitespace() || it == '、' }.let { ja.matches(it) && !jaTooShort.matches(it) }
            Lang.EN -> en.matches(s.replace(",", "").replace(Regex("\\s+"), " "))
            Lang.ZH -> zh.matches(s.filterNot { it.isWhitespace() })
        }
    }
}
