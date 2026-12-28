package dev.contralto.core.ask

import dev.contralto.core.AppEntry
import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.AppMatcher
import java.text.Normalizer

/** One notification, as far as it is needed to read it aloud. Never stored, logged or sent anywhere. */
class Notice(
    val pkg: String,
    val app: String,
    val title: String,
    val text: String,
    val at: Long,
    /** The app's content is not to be read: money, sign-in, an app the owner protects, or one that asks to be kept secret. */
    val closed: Boolean = false,
)

/**
 * 「通知読んで」「さっきの通知なに？」「LINEの通知だけ読んで」: answered from the notifications themselves, without a model and without
 * opening anything. Only questions: a request to change, clear or answer notifications is not one ([parse] is null).
 */
data class NoticeAsk(val scope: Scope, val from: String? = null) {
    enum class Scope { ALL, LAST, COUNT }

    companion object {
        private val I = RegexOption.IGNORE_CASE

        fun parse(command: String, lang: Lang): NoticeAsk? = when (lang) {
            Lang.JA -> ja(Normalizer.normalize(command, Normalizer.Form.NFKC).replace(Regex("""\s+"""), "").trimEnd('。', '.', '!'))
            Lang.EN -> en(command.trim().replace('’', '\'').replace(Regex("""\s+"""), " ").trimEnd('.', '!'))
            Lang.ZH -> zh(Normalizer.normalize(command, Normalizer.Form.NFKC).replace(Regex("""\s+"""), "").trimEnd('。', '.', '!'))
        }

        private val JA_NOT = Regex("設定|オン|オフ|消|切|止|停|許可|ブロック|ミュート|鳴|送|開|閉|削除|返信|返事|返して|答え|まとめて|する(?:と|よう|方法)|来たら|きたら|届いたら|センター|パネル|バー")
        private val JA_ASK = Regex("読んで|読み上げ|教えて|知りたい|確認|チェック|聞かせ|なに|なん|何|ある|あった|[来き](?:て|た)|届い|誰|だれ|どんな|[?]$|は$|通知$")
        private val JA_LAST = Regex("さっき|最後|最新|直近|(?:今|いま)の|(?:今|いま)(?:来|き|届)")
        private val JA_COUNT = Regex("何件|なんけん|いくつ")
        /** Words in front of 通知 that name no app. */
        private val JA_FILL = Regex("^(?:ねえ|えっと|じゃあ|では|ちょっと|新しい|新着|最新|最後|直近|さっき来た|さっききた|さっき|今来た|いま来た|今|いま|今日|全部|すべて|全て|未読|届いた|届いてる|来た|きた|来てる|きてる|スマホ|携帯|私|わたし|俺|僕|の|に|は|から)+")

        private fun ja(c: String): NoticeAsk? {
            if ("通知" !in c || JA_NOT.containsMatchIn(c) || !JA_ASK.containsMatchIn(c)) return null
            val before = c.substringBefore("通知").replace(JA_FILL, "")
            val name = before.removeSuffix("の").removeSuffix("から").removeSuffix("新しい").removeSuffix("最新の").removeSuffix("さっきの").removeSuffix("の")
            // 「天気を見て通知を読んで」 is more than this question.
            if (Regex("[をでて]").containsMatchIn(name.takeLast(1)) || name.length > 24 || "を" in name) return null
            return NoticeAsk(scope(JA_COUNT, JA_LAST, c), name.ifEmpty { null })
        }

        private val EN_NOT = Regex("""\b(?:turn|settings?|mute|unmute|clear|dismiss|enable|disable|open|close|reply|respond|answer|send|delete|remove|silence|block|allow|stop|swipe|expand|when|if|then|and|sounds?|panel|shade|cent(?:er|re))\b""", I)
        private val EN_ASK = Regex("""^(?:please |can you |could you |hey )*(?:read|what|what's|whats|any|check|tell|do i|did i|have i|are there|is there|how many|who|show me my|my|new|latest|last|notifications?)\b""", I)
        private val EN_LAST = Regex("""\b(?:last|latest|newest|most recent|just now|just (?:got|came)|that)\b|\bnotification\b(?! ?s)(?=.*\b(?:was|what)\b)|\b(?:was|what)\b.*\bnotification\b""", I)
        private val EN_COUNT = Regex("""\bhow many\b""", I)
        private val EN_FROM = Regex("""\bnotifications? (?:from|by|in|on) (?:my |the )?(.+?)(?: (?:app|please|now|today))*\??$""", I)
        private val EN_NAMED = Regex("""\b(?:my|the|any|new|last|latest|newest|recent|many|read|unread|that|all|of)((?: [^ ]+){1,3}?) notifications?\b""", I)
        private val EN_FILL = Regex("""\b(?:my|the|any|new|last|latest|newest|most|recent|many|unread|that|all|of|me|just|phone|phone's|are|is|other|more|out|aloud)\b""", I)

        private fun en(c: String): NoticeAsk? {
            if (!Regex("""\bnotifications?\b""", I).containsMatchIn(c) || EN_NOT.containsMatchIn(c) || !EN_ASK.containsMatchIn(c)) return null
            val name = (EN_FROM.find(c) ?: EN_NAMED.find(c))?.groupValues?.get(1)?.replace(EN_FILL, " ")?.replace(Regex(" +"), " ")?.trim().orEmpty()
            return NoticeAsk(scope(EN_COUNT, EN_LAST, c), name.ifEmpty { null })
        }

        private val ZH_NOT = Regex("设置|打开|关闭|关掉|开启|清除|清空|删除|静音|回复|发送|发给|屏蔽|允许|禁止|停止|通知中心|通知栏|如果|的时候|然后|通知(?:他|她|我|你|大家)")
        private val ZH_ASK = Regex("读|念|看看|什么|有|几条|多少|告诉|查看|谁|[?]$|吗$|呢$|通知$")
        private val ZH_LAST = Regex("刚才|刚刚|最后|最新|最近")
        private val ZH_COUNT = Regex("几条|几个|多少")
        private val ZH_FILL = Regex("^(?:请|帮我|给我|一下|朗读|读出|读|念|看看|查看|告诉我|我|有没有|有几条|有几个|有多少条?|有什么|有|几条|多少|什么|新的|新|最新|最近|最后|刚才|刚刚|所有|全部|未读|收到|来自|手机|一条|那条|的)+")

        private fun zh(c: String): NoticeAsk? {
            if ("通知" !in c || ZH_NOT.containsMatchIn(c) || !ZH_ASK.containsMatchIn(c)) return null
            val name = c.substringBefore("通知").replace(ZH_FILL, "").removeSuffix("的").replace(Regex("(?:有没有|有几条|有多少条?|有什么|有|的|新|最新|刚才|发来)+$"), "")
            return if (name.length > 16) null else NoticeAsk(scope(ZH_COUNT, ZH_LAST, c), name.ifEmpty { null })
        }

        private fun scope(count: Regex, last: Regex, c: String) =
            if (count.containsMatchIn(c)) Scope.COUNT else if (last.containsMatchIn(c)) Scope.LAST else Scope.ALL
    }
}

// No \b or \W below: Java and Android disagree on whether Japanese letters are word characters.
/** Is this text a sign-in code or about one? When in doubt it is: such a notification is counted, not read. */
object SecretCode {
    private val I = RegexOption.IGNORE_CASE
    private val ABOUT = Regex(
        "認証|確認(?:用)?(?:コード|番号)|ワンタイム|パスコード|パスワード|暗証|セキュリティ(?:コード|番号)|ログイン|サインイン|本人確認|" +
            "验证码|校验码|动态码|动态密码|口令|密码|登录|登入|驗證碼|密碼|" +
            """(?<![A-Za-z\d])(?:otp|2fa|mfa|passcodes?|passwords?|verif\w+|authenticat\w+|authoriz\w+|one[- ]?time|two[- ]?factor|log[- ]?in|sign[- ]?in|security (?:code|alert))(?![A-Za-z\d])""", I)
    private val WEAK = Regex("""コード|番号|(?<![A-Za-z\d])(?:code|pin|tan)(?![A-Za-z\d])|代码|编号|is your""", I)
    /** 4 to 10 digits, also written apart; or a short mix of capitals and digits ("G-482913", "X7K2QP"). */
    private val DIGITS = Regex("""(?<![\d.,:/])\d(?:[ \-]?\d){3,9}(?![\d,:/]|\.\d)""")
    private val MIXED = Regex("""(?<![A-Za-z\d])(?=[A-Z\d\-]*\d)(?=[A-Z\d\-]*[A-Z])[A-Z\d][A-Z\d\-]{3,11}(?![A-Za-z\d])""")
    private val ONLY = Regex("""[^A-Za-z0-9ぁ-ヿ一-鿿]*(?:[A-Za-z]{1,3}-)?\d(?:[ \-]?\d){2,9}[^A-Za-z0-9ぁ-ヿ一-鿿]*""")

    fun isIn(vararg parts: String): Boolean {
        val ps = parts.map { Normalizer.normalize(it, Normalizer.Form.NFKC) }
        val t = ps.joinToString("\n")
        return ABOUT.containsMatchIn(t) || ps.any { ONLY.matches(it) } ||
            (WEAK.containsMatchIn(t) && (DIGITS.containsMatchIn(t) || MIXED.containsMatchIn(t)))
    }
}

/** Does this text tell about the owner's money (a transfer, a card payment, a balance), whatever app it came with? Prices and shopping are not that. */
object MoneyNews {
    private val I = RegexOption.IGNORE_CASE
    private const val B = """(?<![A-Za-z\d])"""
    private const val E = """(?![A-Za-z\d])"""
    private val ABOUT = Regex(
        "振[りリ]?込|入金|出金|送金|引[きキ]?落(?:と?し|とされ)|口座振替|残高|(?:ご|お)?利用(?:金)?額|(?:ご|お)?請求(?:金)?額|カード(?:の)?(?:ご)?(?:利用|請求)|デビット|口座番号|暗号資産|証券口座|銀行|信用金庫|" +
            "入账|到账|转账|轉帳|汇款|匯款|余额|餘額|扣款|还款|账单|支出|银行|銀行|信用卡|尾号|" +
            B + """(?:bank|deposit(?:s|ed)?|withdraw(?:al|als|n)|wire transfer|direct debit|debited|overdraft|(?:account|card|available|current) balance|balance is|(?:account|card) ending|credit card|debit card|statement is ready)""" + E, I)
    /** Said of money only together with an amount: "Payment of $42 received". */
    private val WEAK = Regex("支払|決済|チャージ|返金|口座|支付|付款|收款|退款|消费|" + B + """(?:pa(?:id|yments?)|transactions?|transfer(?:s|red)?|charged|refund(?:s|ed)?|purchases?|credited|sent you|account)""" + E, I)
    private val AMOUNT = Regex("""[¥$€£₩]\s?\d|\d\s?(?:円|ドル|元|块|ユーロ)|""" + B + """(?:JPY|USD|EUR|GBP|CNY|RMB)\s?\d|\d\s?(?:JPY|USD|EUR|GBP|CNY|RMB|yen|dollars|euros)""" + E, I)

    fun isIn(vararg parts: String): Boolean {
        val t = Normalizer.normalize(parts.joinToString("\n"), Normalizer.Form.NFKC)
        return ABOUT.containsMatchIn(t) || (WEAK.containsMatchIn(t) && AMOUNT.containsMatchIn(t))
    }
}

/** What is said about the notifications. */
object NoticeReader {
    private const val MOST = 5
    private const val LONGEST = 100

    /** [locked]: whoever holds the phone may not be its owner, so only how many there are. */
    fun answer(ask: NoticeAsk, all: List<Notice>, locked: Boolean, lang: Lang): String {
        val s = NoticeSpeech.of(lang)
        val sorted = all.sortedByDescending { it.at }.distinctBy { listOf(it.pkg, it.title, it.text) }
        // A name asked for while locked would tell whether that app or person wrote.
        if (locked) return if (sorted.isEmpty()) s.none(null) else s.locked(sorted.size)
        val found = ask.from?.let { from(it, sorted) } ?: sorted
        if (found.isEmpty()) return s.none(ask.from)
        if (ask.scope == NoticeAsk.Scope.COUNT) return s.count(found.size, ask.from)
        val picked = if (ask.scope == NoticeAsk.Scope.LAST) found.take(1) else found
        val (closed, open) = picked.partition { it.closed }
        val (codes, rest) = open.partition { SecretCode.isIn(it.title, it.text) }
        val (money, plain) = rest.partition { MoneyNews.isIn(it.title, it.text) }
        val out = ArrayList<String>()
        plain.take(MOST).forEach { n -> out += s.one(n.app, n.title.takeUnless { it.isBlank() || it == n.app }?.let(::tidy), tidy(n.text)) }
        if (plain.size > MOST) out += s.more(plain.size - MOST)
        if (codes.isNotEmpty()) out += s.codes(codes.size)
        if (money.isNotEmpty()) out += s.money(money.size)
        closed.groupBy { it.app }.forEach { (app, ns) -> out += s.closed(app, ns.size) }
        return out.joinToString(s.gap)
    }

    /** By app, else by who or what the notification names. A closed app's own words are not searched. */
    private fun from(name: String, all: List<Notice>): List<Notice> {
        val apps = all.map { AppEntry(it.app, it.pkg) }.distinctBy { it.packageName }
        val pkgs = when (val r = AppMatcher.match(name, apps)) {
            is AppMatcher.Result.Match -> setOf(r.app.packageName)
            is AppMatcher.Result.Ambiguous -> r.candidates.map { it.packageName }.toSet()
            AppMatcher.Result.NoMatch -> emptySet()
        }
        if (pkgs.isNotEmpty()) return all.filter { it.pkg in pkgs }
        val who = name.removeSuffix("さん").removeSuffix("くん").removeSuffix("ちゃん").ifEmpty { name }
        return all.filter { !it.closed && it.title.contains(who, ignoreCase = true) }
    }

    private val LINK = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private fun tidy(t: String): String = t.replace(LINK, " ").replace(Regex("""\s+"""), " ").trim().trimEnd('。', '.')
        .let { if (it.length > LONGEST) it.take(LONGEST) + "…" else it }
}

/** The fixed sentences around notifications. */
interface NoticeSpeech {
    val gap: String
    /** The feature is off, or Android has not given the access. */
    val off: String
    /** The access is there but Android has not connected yet. */
    val notReady: String
    /** Only a voice that sends the text away is installed. */
    val noVoice: String
    fun none(from: String?): String
    fun locked(n: Int): String
    fun count(n: Int, from: String?): String
    fun one(app: String, title: String?, text: String): String
    fun more(n: Int): String
    fun codes(n: Int): String
    fun money(n: Int): String
    fun closed(app: String, n: Int): String

    companion object {
        fun of(lang: Lang): NoticeSpeech = when (lang) { Lang.JA -> Ja; Lang.EN -> En; Lang.ZH -> Zh }
    }

    private object Ja : NoticeSpeech {
        override val gap = "。"
        override val off = "通知の読み上げはオフです。コントラルトの設定でオンにしてください"
        override val notReady = "まだ通知を読めません。少し待ってから、もう一度言ってください"
        override val noVoice = "スマホの中だけで話せる声がないので、通知は読み上げません"
        override fun none(from: String?) = if (from == null) "通知はありません" else "${from}の通知はありません"
        override fun locked(n: Int) = "通知が${n}件あります。内容は、ロックを解除してから聞いてください"
        override fun count(n: Int, from: String?) = (from?.let { "${it}の" } ?: "") + "通知は${n}件です"
        override fun one(app: String, title: String?, text: String) = listOfNotNull(app, title, text.ifBlank { null }).joinToString("、")
        override fun more(n: Int) = "ほかに${n}件あります"
        override fun codes(n: Int) = "ログインや認証の通知が${n}件あります。内容は読みません"
        override fun money(n: Int) = "お金についての通知が${n}件あります。内容は読みません"
        override fun closed(app: String, n: Int) = "${app}の通知が${n}件あります。内容は読みません"
    }

    private object En : NoticeSpeech {
        override val gap = ". "
        override val off = "Reading notifications is off. Turn it on in Contralto's settings"
        override val notReady = "I cannot read the notifications yet. Please ask again in a moment"
        override val noVoice = "There is no voice that works on the phone alone, so I do not read notifications aloud"
        private fun n(n: Int) = if (n == 1) "one notification" else "$n notifications"
        override fun none(from: String?) = if (from == null) "There are no notifications" else "There are no notifications from $from"
        override fun locked(n: Int) = "You have ${n(n)}. Unlock the phone and ask again to hear more"
        override fun count(n: Int, from: String?) = "You have ${n(n)}" + (from?.let { " from $it" } ?: "")
        override fun one(app: String, title: String?, text: String) = app + ": " + listOfNotNull(title, text.ifBlank { null }).joinToString(", ")
        override fun more(n: Int) = "And $n more"
        override fun codes(n: Int) = "${n(n).replaceFirstChar { it.uppercase() }} about signing in, which I do not read"
        override fun money(n: Int) = "${n(n).replaceFirstChar { it.uppercase() }} about money, which I do not read"
        override fun closed(app: String, n: Int) = "${n(n).replaceFirstChar { it.uppercase() }} from $app, which I do not read"
    }

    private object Zh : NoticeSpeech {
        override val gap = "。"
        override val off = "朗读通知功能已关闭。请在 Contralto 的设置中打开"
        override val notReady = "现在还不能读取通知，请稍后再说一次"
        override val noVoice = "手机上没有可离线使用的语音，所以不朗读通知"
        override fun none(from: String?) = if (from == null) "没有通知" else "没有${from}的通知"
        override fun locked(n: Int) = "有${n}条通知。请解锁后再问我内容"
        override fun count(n: Int, from: String?) = (from?.let { "${it}" } ?: "") + "有${n}条通知"
        override fun one(app: String, title: String?, text: String) = listOfNotNull(app, title, text.ifBlank { null }).joinToString("，")
        override fun more(n: Int) = "另外还有${n}条"
        override fun codes(n: Int) = "有${n}条登录或验证相关的通知，内容不朗读"
        override fun money(n: Int) = "有${n}条与钱款有关的通知，内容不朗读"
        override fun closed(app: String, n: Int) = "${app}有${n}条通知，内容不朗读"
    }
}
