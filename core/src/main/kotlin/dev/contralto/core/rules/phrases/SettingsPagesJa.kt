package dev.contralto.core.rules.phrases

/** Japanese 「(設定で)Wi-Fiの設定を開いて」 — settings pages by name. What Contralto says: [dev.contralto.core.i18n.ModeMessages]. */
object SettingsPagesJa : SettingsPagesTable {
    /** Page key → its name pattern (whole object; first match wins). */
    val PAGES: List<Pair<String, Regex>> = listOf(
        "DATE" to Regex("""日付と時刻|日付(?:・|と)?時間|日時"""),
        "ACCESSIBILITY" to Regex("""ユーザー補助|アクセシビリティ"""),
        "AIRPLANE" to Regex("""機内モード|フライトモード"""),
        "DND" to Regex("""おやすみモード|サイレントモード|通知のミュート"""),
        "MOBILE_DATA" to Regex("""モバイルデータ|モバイルネットワーク|データ通信"""),
        "WIFI" to Regex("""Wi-?Fi|ＷｉＦｉ|ワイファイ|無線LAN""", RegexOption.IGNORE_CASE),
        "BLUETOOTH" to Regex("""Bluetooth|ブルートゥース|ブルーツース""", RegexOption.IGNORE_CASE),
        "LOCATION" to Regex("""位置情報|GPS""", RegexOption.IGNORE_CASE),
        "DISPLAY" to Regex("""ディスプレイ|画面|明るさ"""),
        "SOUND" to Regex("""サウンド|音|着信音"""),
        "BATTERY" to Regex("""バッテリー|電池"""),
        "NOTIFICATIONS" to Regex("""通知"""),
        "APPS" to Regex("""アプリ(?:一覧)?"""),
        "STORAGE" to Regex("""ストレージ|保存容量"""),
        "LANGUAGE" to Regex("""言語"""),
    )
    /** An "open / show" request at the end. */
    val OPEN = Regex("""(?:を)?(?:開いて|出して|表示して|見せて|開く|開ける)(?:ください)?$""")
    /** Never a page open: a change (「Wi-Fiをオンにして」). */
    val CHANGE = Regex("""オン|オフ|にして|切って|消して|上げ|下げ|変えて|変更""")
    /** Optional lead-in naming the Settings app. */
    val SETTINGS_CONTEXT = Regex("""^設定(?:アプリ)?(?:で|の)""")
    /** Optional tail: 「…の設定」「…設定」「…の画面」. */
    val TAIL = Regex("""(?:の)?(?:設定|画面)$""")
    val NOT_AVAILABLE = dev.contralto.core.i18n.ModeMessages.Ja.settingsNotAvailable
    /** Opened, but not in the split's Settings pane: the split got hidden behind another Settings window. */
    val PANE_LOST = dev.contralto.core.i18n.ModeMessages.Ja.settingsPaneLost
    val LOOP_STOPPED = dev.contralto.core.i18n.ModeMessages.Ja.loopStopped
    val TOO_MANY_BACKS = dev.contralto.core.i18n.ModeMessages.Ja.tooManyBacks

    override val pages get() = PAGES
    override fun spoken(command: String): SettingsPagesTable.Spoken? {
        val c = command.trim().replace(Regex("""[\s　]+"""), "").trimEnd('。', '！', '!', '？', '?')
        if (!OPEN.containsMatchIn(c) || CHANGE.containsMatchIn(c)) return null
        val named = SETTINGS_CONTEXT.containsMatchIn(c)
        val obj = c.replace(OPEN, "").replace(SETTINGS_CONTEXT, "")
        val hadTail = TAIL.containsMatchIn(obj)
        return SettingsPagesTable.Spoken(obj.replace(TAIL, ""), named || hadTail)
    }
}
