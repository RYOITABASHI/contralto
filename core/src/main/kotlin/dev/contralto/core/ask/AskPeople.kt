package dev.contralto.core.ask

import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.CommandText

/**
 * The people and companies a question names, found without the model: an answer about somebody else must not be spoken as
 * the answer to it. Only clear forms count (さん, 様, 「…との打ち合わせ」, "with X", 「和…的」); roles such as 取引先 are no names.
 */
internal object AskPeople {
    private const val NAME = "[一-龥々ァ-ヶーA-Za-z0-9&.]"
    private val HONORIFIC = Regex("($NAME{1,16}|[ぁ-んー]{2,8})(?:さん|様|さま|氏|くん|君)")
    private val WITH = Regex("($NAME{2,16})(?:との|と(?=(?:会う|会い|話す|話し|打ち合わせ|打合せ|ミーティング|会議|面談|商談|約束)))")
    private val MAIL_FROM = Regex("($NAME{2,16})から(?:の|来た|きた|届いた|もらった)(?:メール|連絡|返信|返事|招待|案内)")
    private val EN = Regex("\\b(?:with|from|by|did|has)\\s+((?:(?:Mr|Ms|Mrs|Dr)\\.?\\s+)?[A-Z][\\w&.-]*(?:\\s+[A-Z][\\w&.-]*){0,3})")
    private val EN_OWN = Regex("\\b([A-Z][\\w&.-]+)['’]s\\b")
    private val ZH = Regex("(?:和|跟|与|與)([一-龥]{2,4}?)(?:的|先生|女士|经理|开会|见面|约|在)|([一-龥]{2,3})(?:先生|女士|经理)?(?:发|寄)(?:来|给我|的)")

    private val OF_JA = Regex("($NAME{2,16})の(?:[一-龥々ァ-ヶーA-Za-z]{1,12}|[ぁ-ん]{2,8})(?:さん|様|さま|氏|くん|君)")
    private val OF_EN = Regex("\\b(?!Mail|Email)[A-Z][\\w.-]+\\s+(?:from|at|of)\\s+([A-Z][\\w&.-]*(?:\\s+[A-Z][\\w&.-]*){0,3})")
    private val OF_ZH = Regex("(?:和|跟|与|與)?([一-龥]{2,8}?)的[一-龥]{1,3}(?:先生|女士|经理|小姐)")

    private val ROLES = ("取引先 お客 客 お客様 顧客 上司 部下 同僚 先方 相手 相手方 担当 担当者 幹事 皆 皆様 みな みんな 家族 友達 友人 会社 学校 先生 医者 お医者 歯医者 美容師 大家 業者 店 お店 奥 旦那 子供 お子 お母 お父 母 父 兄 姉 弟 妹 " +
        "娘 息子 郵便屋 隣 どなた 誰 何 弊社 御社 当社 チーム 全員 メンバー mr ms mrs dr the my our me i it team boss client customer family school work home google calendar mail gmail " +
        "monday tuesday wednesday thursday friday saturday sunday january february march april may june july august september october november december today tomorrow 同事 老板 客户 家人 朋友 老师 医生 大家 他们").split(' ').map(AskText::norm).toSet()

    fun named(command: String, lang: Lang): Set<String> {
        val c = CommandText.nfkc(command)
        val found = when (lang) {
            Lang.JA -> listOf(HONORIFIC, WITH, MAIL_FROM)
            Lang.EN -> listOf(EN, EN_OWN)
            Lang.ZH -> listOf(ZH)
        }.flatMap { p -> p.findAll(c).map { m -> m.groupValues.drop(1).joinToString("") } }
        return clean(found) - company(command, lang)
    }

    /**
     * What the question puts in front of the person (「青葉商事の田中さん」, "Ken from Birch Labs"). Somebody of the same
     * name elsewhere is no match: an answer in which these words do not occur must say so.
     */
    fun company(command: String, lang: Lang): Set<String> {
        val c = CommandText.nfkc(command)
        return clean(when (lang) { Lang.JA -> OF_JA; Lang.EN -> OF_EN; Lang.ZH -> OF_ZH }.findAll(c).map { it.groupValues[1] }.toList())
    }

    /** A name as a model gives it, cut like the names of a question. */
    fun stated(name: String): Set<String> = clean(listOf(CommandText.nfkc(name)))

    private fun clean(found: List<String>): Set<String> {
        // The same splitting as for a search, so that dates, particles and topics fall away.
        return found.flatMap { AskText.words(it) }.filter { it.length > 1 && it !in ROLES && AskText.synonyms(it).isEmpty() && AskText.wordScore(it, "打ち合わせ会議") < 0.5 }.toCollection(LinkedHashSet())
    }
}
