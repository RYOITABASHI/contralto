package dev.contralto.core.rules.phrases

/**
 * Japanese device-status questions (「Wi-Fiの状態は？」「バッテリーは？」). The answers: [dev.contralto.core.i18n.ModeMessages].
 */
object StatusPhrasesJa : StatusPhrases {
    /** A request to change / open something, never a status question (「Wi-Fiをオンにして」「音量を上げて」). */
    val CHANGE = Regex("""(?:に|を)(?:して|しろ|変えて|開いて)|(?:オン|オフ)にして|(?:上げ|下げ|切っ|消し|つけ|入れ|止め|開い)て|設定(?:で|を)""" +
        // Bare change requests without にして (「機内モードをオフ」「Wi-Fiオフ」「音量上げ」). The recogniser usually drops
        // ？, so 「Wi-Fiはオン」「機内モードってオフ」 (topic particle) stay questions.
        """|を(?:オン|オフ|上げ|下げ|切|消)|(?<![はて])(?:オン|オフ)$|(?:上げ|下げ|上げる|下げる|切って|消して|切る|消す)$""")
    /** 「何時に着く？」「何時ごろ到着する？」: navigation ETA, not the clock. */
    val ARRIVAL = Regex("""着|到着|つく|帰れ|出発|出る""")
    /** A question marker somewhere in the command. */
    val QUESTION = Regex("""[？?]$|状態|いくつ|何|なん|どれくらい|どのくらい|残量|なって(?:る|いる)|入って(?:る|いる)|ついて(?:る|いる)|つながって|接続|(?:は|って)$|(?:オン|オフ)(?:です)?か?$|ですか$|してる$|なの$|かな$""")

    /** Query keywords (the first match wins). */
    val KEYS: List<Pair<String, Regex>> = listOf(
        "WIFI" to Regex("""Wi-?Fi|ＷｉＦｉ|ワイファイ|無線LAN""", RegexOption.IGNORE_CASE),
        "INTERNET" to Regex("""ネット|インターネット|オンライン"""),
        "BLUETOOTH" to Regex("""Bluetooth|ブルートゥース|ブルーツース""", RegexOption.IGNORE_CASE),
        "AIRPLANE" to Regex("""機内モード|フライトモード"""),
        "MOBILE_DATA" to Regex("""モバイルデータ|データ通信"""),
        // Not 「写真の位置情報は？」, but 「スマホの位置情報はオン？」.
        "LOCATION" to Regex("""(?<!の)位置情報|(?:スマホ|端末|携帯|電話)の位置情報|GPS""", RegexOption.IGNORE_CASE),
        "DND" to Regex("""おやすみモード|通知(?:を)?(?:ミュート|オフ)|Do ?Not ?Disturb""", RegexOption.IGNORE_CASE),
        "RINGER" to Regex("""マナーモード|サイレント(?:モード)?|バイブ"""),
        "VOLUME" to Regex("""音量|ボリューム"""),
        "BATTERY" to Regex("""バッテリー|電池|充電|残量"""),
        // Anchored: 「到着は何時？」 (navigation) and 「明日の天気は？」 are not the clock.
        "DATE" to Regex("""^(?:今日|きょう)?(?:は|って)?(?:何日|何曜日?|日付)"""),
        "TIME" to Regex("""^(?:今|いま)?(?:は|って)?(?:何時|時刻|今の時間)"""),
    )

    val UNKNOWN = dev.contralto.core.i18n.ModeMessages.Ja.statusUnknown

    override fun clean(command: String) = command.trim().replace(Regex("""[\s　]+"""), "").trimEnd('。', '！', '!')
    override val change get() = CHANGE
    override val question get() = QUESTION
    override val keys get() = KEYS
    override val arrival get() = ARRIVAL
}
