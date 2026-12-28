package dev.contralto.core.ask

import dev.contralto.core.rules.CommandText

/** [MAYBE]: a question that code cannot place; [AskSorter] may. */
enum class AskRoute { NO, MAYBE, YES }

/**
 * Is a command a question about what is in the mail or the calendar? Strict on purpose: whatever is not clearly one, or
 * also asks for a change ("when is it, and add it"), stays on the path it has always taken.
 */
object AskRouter {
    private val I = RegexOption.IGNORE_CASE

    /** 「送ってくれた」「転送してもらった」「書いてある」: what somebody else did or what is there, not a request. */
    private val RECEIVED = Regex("(?:送って|転送して|返信して|返して|メールして|連絡して|伝えて|予約して|変更して)(?:き|くれた|いた|もらった|あった|きた|ある)|(?:入れ|登録し|追加し|予約し|書い)て(?:あ[るっり]|い[たる])|書いてくれた")

    /** Any request to change, send, buy or delete something, also next to a question. */
    private val WRITE_JA = Regex(
        "(?:登録|追加|リマインド|メモ|作成|変更|リスケ|セット|設定|返信|返事|送信|送金|転送|返答|振込|購入|注文|課金|削除|キャンセル|メール|連絡|予約|共有|保存|招待|アーカイブ|コピー)(?:を|も)?(?:し(?:て|と|ろ|たい|ない)|お願い|頼む)" +
            "|(?:入れ|いれ|加え|ずら|遅らせ|早め|動かし|直し|延ばし|伸ばし|残し|返し|伝え|捨て|消し|変え|断っ|書い|作っ|送っ|払っ|買っ|取り消し|押さえ|知らせ|思い出させ)(?:て|と[いけ]|で|ちゃって|たい)",
    )
    private val WRITE_EN = Regex(
        "(?:^|[,.;?!]\\s*|\\b(?:and|then|please|you|also|just|to|or)\\s+)(?:add|put|block|create|schedule|remind|set|save|book|move|push|shift|change|reschedule|postpone|update|make|note|mark|enter|register|extend" +
            "|reply|respond|send|forward|e-?mail|text|message|pay|transfer|buy|purchase|order|delete|remove|erase|cancel|unsubscribe|archive|share|invite|write|copy|accept|decline)\\b",
        I,
    )
    private val WRITE_ZH = Regex("(?:添加|加到|加入|创建|新建|设置|提醒我|修改|改到|改成|推迟|删除|取消掉|回复|发送|转发|发给|发邮件|写邮件|支付|付款|购买|预订|存档|保存)(?!了|的)|帮我(?:订|发|写|记|加|改|删|回)")

    private val MAIL = Regex("メール|受信(?:箱|トレイ)|\\be-?mails?\\b|\\bmails?\\b|\\binbox\\b|邮件|邮箱|收件箱", I)
    private val CALENDAR = Regex("カレンダー|予定(?!地|価格|通り|どおり)|スケジュール|\\bcalendar\\b|\\b(?:my|our) (?:schedule|agenda|appointments?|events?)\\b|\\bappointments?\\b|日历|日程|行程", I)
    /** Arranged things that are found in mails and calendars. Not shops, flights or matches: those questions go to the web. */
    private val ARRANGED = Regex(
        "打ち?合わ?せ|うちあわせ|ミーティング|会議(?![室場])|商談|面談|面接|アポ(?!ロ)|予約|MTG|飲み会|忘年会|新年会|懇親会|歓迎会|送別会|会食|締め?切り?|説明会|内見|点検|見学|視察" +
            "|\\b(?:meetings?|(?:the|my|our) (?:call|booking|reservation|interview|deadline|demo|visit|sync|review)|interview with|call with|appointment)\\b|会议|开会|面试|预约|聚餐|截止",
        I,
    )
    private val WH = Regex(
        "いつ|何時(?!間)|何日(?!間)|何曜|どこ|だれ|誰|いくら|\\b(?:when|where|who|what|what's|when's|where's|who's|how much)\\b|什么时候|几点|几号|星期几|哪里|在哪|谁|多少钱",
        I,
    )
    /** Enough of a question when mail or the calendar is named. */
    private val ASKS = Regex(
        "何て|なんて|なに|何(?:が|か|を|と|の|件|通|だ)|教えて|(?:ある|あります|入ってる|入ってます|来てる|来てます|来た|来ました|届いた|届いてる|届きました|書いてある)(?:か|かな)?\\s*[?？]?$|[?？]\\s*$|ですか|ますか" +
            "|^\\s*(?:is|are|do|does|did|has|have|any|which|tell me|how many)\\b|(?:吗|呢|什么|告诉我|有没有|写了)",
        I,
    )
    /** The app itself, a place nearby, the way there, the screen: not content. */
    private val NOT_CONTENT = Regex(
        "設定|アプリ|通知|アイコン|ボタン|画面|文字サイズ|パスワード|容量|近く|最寄|行き方|までの道|ルート|ナビ|検索して|開いて|開けて|表示して|見せて|読み上げて|書き方|作り方|使い方|例文|英語で|翻訳|意味" +
            "|\\b(?:settings?|app|notifications?|icon|button|screen|password|nearest|near me|directions?|route|navigate|open|search the web|google|translate|how (?:do|can|to)|read (?:it )?aloud)\\b|设置|应用|通知|附近|怎么(?:去|走|写|用)|打开|翻译",
        I,
    )

    /** [otherApps]: the command names an installed app that is neither mail nor calendar (「LINEで…」). */
    fun isQuestion(command: String, otherApps: Boolean = false): Boolean {
        val c = CommandText.nfkc(command).trim()
        if (otherApps || c.length !in 4..200 || NOT_CONTENT.containsMatchIn(c) || asksForChange(c)) return false
        return if (MAIL.containsMatchIn(c) || CALENDAR.containsMatchIn(c)) WH.containsMatchIn(c) || ASKS.containsMatchIn(c)
        else ARRANGED.containsMatchIn(c) && WH.containsMatchIn(c)
    }

    /** The form of a question: question words, endings and marks of the three languages (closed classes, no topics). */
    private val FORM = Regex(
        "[?？]\\s*$|(?:何(?!か)|なに(?!か)|なん(?=だ|て|の|で|じ|に)|いつ(?!も|か|でも)|どこ(?!か|でも)|だれ(?!か)|誰(?!か)|どれ|どの|どっち|どちら|どんな|いくら|いくつ|どう(?!か|ぞ)|なぜ)" +
            "|(?:っけ|かな|ですか|ますか|でしょうか|のか|教えて(?:ください|くれる|ほしい)?)\\s*[。！!]*$" +
            "|^\\s*(?:when|where|who|whose|what|which|why|how|is|are|am|was|were|do|does|did|has|have|had|tell me)\\b|\\b(?:when|where|who|what|which|how (?:much|many|long)) " +
            "|吗|呢\\s*$|什么|几[点号天个月]|哪|谁|多少|多久|怎么|来着|有没有|告诉我",
        I,
    )
    /** A request to do something: 「…して」「…してくれる？」, "can you …", 「帮我…」. 「教えて」 asks to be told. */
    private val REQUEST = Regex(
        "(?<!っ)(?<!教え)(?<!おしえ)(?:て|(?<=[んい])で)(?:ください|下さい|くれ(?:る|ない|ます|ません)?か?|もらえ(?:る|ます)か?|ほしい|ちょうだい)?\\s*[。！!？?]*$|^\\s*(?:please|can you|could you|would you|will you|let's|i want|i'd like)\\b|^(?:请|帮我|给我)",
        I,
    )

    /** [YES]: names the mail, the calendar or something arranged. [MAYBE]: any other question that asks for no change and no app. */
    fun route(command: String, otherApps: Boolean = false): AskRoute {
        if (isQuestion(command, otherApps)) return AskRoute.YES
        val c = CommandText.nfkc(command).trim()
        val no = otherApps || c.length !in 4..200 || NOT_CONTENT.containsMatchIn(c) || asksForChange(c) || REQUEST.containsMatchIn(c) || !FORM.containsMatchIn(c)
        return if (no) AskRoute.NO else AskRoute.MAYBE
    }

    /** References to displayed/web content and explicit lookups need observations even when phrased as questions. */
    private val SCREEN_DEPENDENT = Regex(
        "この|その|あの|画面|ページ|サイト|記事|調べ|検索|\\b(?:this|that|these|those|screen|page|site|article|look up|search)\\b|这个|那个|屏幕|页面|网页|查找|搜索",
        I,
    )

    /** Clear general-knowledge questions can be answered without exposing the foreground screen. Ambiguity stays false. */
    fun screenIndependent(command: String, otherApps: Boolean = false): Boolean {
        val c = CommandText.nfkc(command).trim()
        return !SCREEN_DEPENDENT.containsMatchIn(c) && route(c, otherApps) == AskRoute.MAYBE
    }

    private val SENDER = Regex("(?:誰|だれ|どなた)から|\\bwho(?:'s| is| was| are| were)?\\b.*\\bfrom\\b|\\bwho (?:sent|wrote|mailed|emailed)\\b|谁(?:发|寄|来)|来自谁", I)
    private val MORE = Regex("いつ|何時|どこ|いくら|何て|なんて|内容|書いて|言って|\\b(?:when|where|what|how|say|says|said|about what)\\b|什么|几点|哪|多少", I)

    /** Only who sent it is asked: the list shows that, no mail has to be opened. */
    fun onlySender(command: String): Boolean = CommandText.nfkc(command).let { SENDER.containsMatchIn(it) && !MORE.containsMatchIn(it) }

    fun asksForChange(command: String): Boolean {
        val c = RECEIVED.replace(CommandText.nfkc(command), "")
        return WRITE_JA.containsMatchIn(c) || WRITE_EN.containsMatchIn(c) || WRITE_ZH.containsMatchIn(c)
    }

    /** The question names the mail itself (「メールで…」): the calendar alone is then no answer. */
    fun namesMail(command: String): Boolean = MAIL.containsMatchIn(CommandText.nfkc(command))
    fun namesCalendar(command: String): Boolean = CALENDAR.containsMatchIn(CommandText.nfkc(command))
}
