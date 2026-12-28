package dev.contralto.core.rules.phrases

/**
 * Japanese phrasings for navigation (Google Maps) commands, as [dev.contralto.core.mode.Driving.parse] reads them. Matched
 * against the command with spaces and the final punctuation removed. What Contralto says: [dev.contralto.core.i18n.ModeMessages].
 */
object NavPhrasesJa : NavPhrases {
    /** 「新宿駅までナビして」「新宿駅に行きたい」. Group 1: the place. */
    val GO_TO = listOf(
        Regex("""^(.+?)まで(?:ナビ|案内|連れて(?:行|い)って|行って)"""),   // 「新宿駅までナビして」「新宿駅まで案内して」
        Regex("""^(.+?)(?:に|へ)(?:行きたい|ナビして|案内して|向かって)"""),   // 「新宿駅に行きたい」
    )
    private val DEST = Regex("""^(?:目的地を|行き先を)?(.+?)(?:に|へ)(?:変更|変えて|行きたい|行って|向かって|案内して|ナビして)""")
    private val STOP = Regex("""^(.+?)(?:を|に)?(?:経由地|経由|立ち寄り)(?:に|として|で)?(?:追加|寄って|寄りたい|入れて)""")
    private val STOP2 = Regex("""^(?:途中で|途中に)(.+?)(?:に|へ)?(?:寄って|寄りたい|立ち寄って)""")

    override fun clean(command: String): String = command.trim().trimEnd('。', '？', '?', '！', '!').replace(" ", "").replace("　", "")
    override val stopNavigation = Regex("ナビ(?:を)?(?:終了|終わ|止め|やめ|停止)|案内(?:を)?(?:終了|止め|やめ)")
    override val avoidWhat = Regex("有料(?:道路)?|高速(?:道路)?|フェリー")
    override val avoidVerb = Regex("避け|使わ|なし|回避")
    override val addStop = listOf(STOP, STOP2)
    override val startNavigation = Regex("ナビ(?:を)?(?:開始|始め|スタート)|案内(?:を)?(?:開始|始め)")
    override val eta = Regex("(?:到着|着く|つく)(?:時刻|時間|のは)|到着は何時|何時に(?:着|つ)|何分(?:で|くらい)?(?:着|つ)|到着予定")
    override val etaWhileNavigating = Regex("あと何分")
    override val nextTurn = Regex("次(?:は|の)?(?:どこで|どっちに|曲がる|交差点|案内)|どこで曲が")
    override val distance = Regex("あと何(?:キロ|km|メートル)|残り(?:の)?距離")
    override val distanceWhileNavigating = Regex("あとどれくらい|何キロ")
    override val route = Regex("どの(?:道|ルート)|ルート(?:を)?教えて|経路を教えて")
    override fun destinationLead(c: String) = c.startsWith("目的地を") || c.startsWith("行き先を")
    override val destination = DEST
    override val goTo get() = GO_TO
    override val destinationHint = Regex("目的地|行き先|ナビ|案内|向か")
    override fun place(raw: String) = raw.removePrefix("目的地を").removePrefix("行き先を")
    override val tolls = Regex("有料")
    override val highways = Regex("高速")
    override val ferries = Regex("フェリー")
}
