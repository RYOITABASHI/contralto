package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang

/**
 * Navigation commands per language ([dev.contralto.core.mode.Driving.parse] checks them in this order: stop, avoid, add a
 * stop, start, ETA, next turn, distance, route, destination). Group 1 of the place regexes: the place.
 */
interface NavPhrases {
    fun clean(command: String): String
    val stopNavigation: Regex
    /** Avoid tolls / highways / ferries: both must match. */
    val avoidWhat: Regex
    val avoidVerb: Regex
    val addStop: List<Regex>
    val startNavigation: Regex
    val eta: Regex
    /** "Time left", 「あと何分」: about the arrival only while navigating; else it may be a timer or a film. */
    val etaWhileNavigating: Regex
    val nextTurn: Regex
    val distance: Regex
    /** "How far", 「何キロ」: about the way only while navigating; else it may be a run or a weight. */
    val distanceWhileNavigating: Regex
    val route: Regex
    /** The command starts with "destination …": only [destination] can make it a destination change. */
    fun destinationLead(c: String): Boolean
    val destination: Regex
    val goTo: List<Regex>
    /** A [destination] match without a lead needs one of these words. */
    val destinationHint: Regex
    /** The place as spoken (any lead word removed). */
    fun place(raw: String): String
    /** google.navigation avoid=: t / h / f. */
    val tolls: Regex
    val highways: Regex
    val ferries: Regex

    companion object {
        fun of(lang: Lang): NavPhrases = when (lang) {
            Lang.JA -> NavPhrasesJa
            Lang.EN -> NavPhrasesEn
            Lang.ZH -> NavPhrasesZh
        }
    }
}

object NavPhrasesEn : NavPhrases {
    private val I = RegexOption.IGNORE_CASE
    override fun clean(command: String): String =
        dev.contralto.core.rules.CommandText.clean(command, Lang.EN).replace(Regex("""\s+"""), " ").trimEnd('.', '?', '!').trim()
    override val stopNavigation = Regex("""\b(?:stop|end|exit|cancel|quit|close)\s+(?:the\s+)?(?:navigation|directions|route\s+guidance|guidance)\b""", I)
    override val avoidWhat = Regex("""\b(?:tolls?|toll\s+roads?|highways?|motorways?|freeways?|ferr(?:y|ies))\b""", I)
    override val avoidVerb = Regex("""\b(?:avoid|avoiding|no|without|skip)\b""", I)
    override val addStop = listOf(
        Regex("""^add\s+(?:a\s+stop\s+(?:at|for)\s+)(.+)$""", I),
        Regex("""^add\s+(.+?)\s+as\s+a\s+(?:stop|waypoint)$""", I),
        Regex("""^(?:stop\s+by|swing\s+by|stop\s+at)\s+(.+?)\s+on\s+the\s+way$""", I),
    )
    override val startNavigation = Regex("""^(?:start|begin|resume)\s+(?:the\s+)?(?:navigation|directions|guidance)$""", I)
    override val eta = Regex(
        """\b(?:eta|arrival\s+time|when\s+(?:will|do|are)\s+(?:we|i)\s+(?:get\s+there|arrive)|what\s+time\s+(?:will|do)\s+(?:we|i)\s+(?:get\s+there|arrive)|how\s+(?:long|many\s+minutes)\s+(?:until|till)\s+(?:we|i)\s+(?:get\s+there|arrive))\b""",
        I,
    )
    override val etaWhileNavigating = Regex("""\b(?:how\s+(?:long|many\s+minutes)\s+(?:until|till|to\s+go|left|more)|time\s+(?:left|remaining))\b""", I)
    override val nextTurn = Regex("""\b(?:next\s+turn|where\s+do\s+i\s+turn|which\s+way\s+(?:next|do\s+i\s+go)|next\s+(?:direction|instruction))\b""", I)
    override val distance = Regex("""\b(?:how\s+far\s+(?:is\s+)?(?:left|to\s+go)|how\s+far\s+(?:do|have)\s+(?:we|i)\s+(?:have\s+|got\s+)?(?:left|to\s+go)|distance\s+(?:left|remaining|to\s+go)|how\s+many\s+(?:miles|kilometers|kilometres|km)\s+(?:left|to\s+go|more))\b""", I)
    override val distanceWhileNavigating = Regex("""\bhow\s+far\b""", I)
    override val route = Regex("""\b(?:which\s+(?:road|route|way)\s+(?:are\s+we|am\s+i)\s+(?:taking|on)|what\s+route|tell\s+me\s+the\s+route|which\s+route)\b""", I)
    private val LEAD = Regex("""^(?:change|set|switch)\s+(?:the\s+)?destination\s+to\s+""", I)
    override fun destinationLead(c: String) = LEAD.containsMatchIn(c)
    override val destination = Regex("""^(?:change|set|switch)\s+(?:the\s+)?destination\s+to\s+(.+)$""", I)
    /** Never "go to X" / "take me to X": those open apps and screens (tier 0). */
    override val goTo = listOf(
        Regex("""^(?:navigate|drive|get\s+directions|directions|start\s+navigation|navigation)\s+to\s+(.+)$""", I),
    )
    override val destinationHint = Regex("""\bdestination\b""", I)
    override fun place(raw: String) = raw.replace(LEAD, "").trim()
    override val tolls = Regex("""\btolls?\b|toll\s+roads?""", I)
    override val highways = Regex("""\b(?:highways?|motorways?|freeways?)\b""", I)
    override val ferries = Regex("""\bferr(?:y|ies)\b""", I)
}

object NavPhrasesZh : NavPhrases {
    override fun clean(command: String): String =
        dev.contralto.core.rules.CommandText.clean(command, Lang.ZH).replace(Regex("""\s+"""), "").trimEnd('。', '？', '?', '！', '!')
    override val stopNavigation = Regex("(?:结束|停止|退出|关闭|取消)(?:导航|路线引导)|导航(?:结束|停止)")
    override val avoidWhat = Regex("收费(?:路|站|公路|道路)?|高速(?:公路)?|轮渡")
    override val avoidVerb = Regex("避开|不走|避免|绕开|不要走|别走")
    override val addStop = listOf(
        Regex("""^(?:添加|加上?)(.+?)(?:为|作为)途经点$"""),
        Regex("""^(?:途中|路上)(?:去|经过|顺路去|停一下)(.+)$"""),
        Regex("""^(?:顺路|顺便)(?:去|经过)(.+)$"""),
    )
    override val startNavigation = Regex("(?:开始|启动|开启)导航|导航开始")
    override val eta = Regex("几点(?:到|能到|到达)|什么时候(?:到|能到|到达)|多久(?:到|能到)|到达时间|预计到达")
    override val etaWhileNavigating = Regex("还要多久|还有多久")
    override val nextTurn = Regex("下一个路口|在哪(?:里|儿)?(?:转弯|拐)|下一步(?:怎么走|往哪)|往哪(?:边|里)?拐")
    override val distance = Regex("还有多远|还剩多远|还有几公里|剩余距离|还有多少公里")
    override val distanceWhileNavigating = Regex("多远|几公里|多少公里")
    override val route = Regex("走(?:哪条|什么)(?:路|路线)|(?:告诉我|说一下)路线|哪条路线")
    private val LEAD = Regex("^(?:把)?(?:目的地|终点)(?:改成|改为|设为|换成|更改为)")
    override fun destinationLead(c: String) = LEAD.containsMatchIn(c)
    override val destination = Regex("^(?:把)?(?:目的地|终点)(?:改成|改为|设为|换成|更改为)(.+)$")
    /** Never a bare 去X: 「去设置」 opens a screen (tier 0). */
    override val goTo = listOf(Regex("^(?:导航到|导航去|开车去|开车到|带我去|带我到)(.+)$"))
    override val destinationHint = Regex("目的地|终点")
    override fun place(raw: String) = raw.replace(LEAD, "")
    override val tolls = Regex("收费")
    override val highways = Regex("高速")
    override val ferries = Regex("轮渡")
}
