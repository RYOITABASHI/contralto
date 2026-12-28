package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang

/**
 * Device-status questions per language ([dev.contralto.core.mode.DeviceStatus.parse]): not a [change] request, has a
 * [question] marker, and the first of [keys] that matches names the query ([dev.contralto.core.mode.DeviceStatus.Query]).
 */
interface StatusPhrases {
    fun clean(command: String): String
    val change: Regex
    val question: Regex
    val keys: List<Pair<String, Regex>>
    /** A TIME question that is about arriving / leaving (navigation ETA), not the clock. */
    val arrival: Regex

    companion object {
        fun of(lang: Lang): StatusPhrases = when (lang) {
            Lang.JA -> StatusPhrasesJa
            Lang.EN -> StatusPhrasesEn
            Lang.ZH -> StatusPhrasesZh
        }
    }
}

object StatusPhrasesEn : StatusPhrases {
    private val I = RegexOption.IGNORE_CASE
    override fun clean(command: String) = command.trim().replace(Regex("""\s+"""), " ").trimEnd('.', '!').trim()
    /** "turn on Wi-Fi", "open Wi-Fi settings", "set the volume to 5", "mute", "connect to Wi-Fi". */
    /** Also bare "Wi-Fi off" / "volume up" (no question word: the recogniser usually drops "?"). */
    override val change = Regex(
        """^(?:please\s+)?(?:turn|switch|set|make|open|put|enable|disable|toggle|mute|unmute|raise|lower|increase|decrease|connect|disconnect|start|stop|go\s+to|show)\b|\b(?:turn|switch)\s+(?:it\s+)?(?:on|off)\b|\bsettings\b|^(?!(?:is|are|am|do|does|what|whats|what's|how|which|check|tell)\b)[\w\s'-]*\b(?:on|off|up|down)$""",
        I,
    )
    override val arrival = Regex("""\b(?:arrive|arriving|arrival|get\s+(?:there|home)|reach|leave|depart)\b""", I)
    override val question = Regex(
        """\?$|^(?:is|are|am|do|does|what|what's|whats|how|which|when|tell\s+me|check)\b|\b(?:status|state|level|left|remaining)\b""",
        I,
    )
    override val keys: List<Pair<String, Regex>> = listOf(
        "WIFI" to Regex("""\bwi-?fi\b|\bwlan\b|\bwireless\b""", I),
        "INTERNET" to Regex("""\binternet\b|\bonline\b|\bnet\s+connection\b""", I),
        "BLUETOOTH" to Regex("""\bbluetooth\b""", I),
        "AIRPLANE" to Regex("""\b(?:airplane|aeroplane|flight)\s+mode\b""", I),
        "MOBILE_DATA" to Regex("""\b(?:mobile|cellular)\s+data\b""", I),
        // The phone's switch only: "the location of my event" is a place, to be read in its app.
        "LOCATION" to Regex("""\bgps\b|\blocation\s+(?:services?|access|mode|status)\b(?!\s+(?:of|for)\b)|""" +
            """\blocation\s+(?:is\s+)?(?:(?:still|currently|now|turned|switched)\s+)*(?:on|off|enabled|disabled|active)(?:\s+or\s+(?:off|not))?(?:\s+(?:right\s+)?now)?(?:\s+on\s+(?:my|this|the)\s+phone)?\??$""", I),
        "DND" to Regex("""\bdo\s+not\s+disturb\b|\bdnd\b""", I),
        "RINGER" to Regex("""\b(?:silent|vibrate|ringer)\b""", I),
        "VOLUME" to Regex("""\bvolume\b""", I),
        "BATTERY" to Regex("""\bbattery\b|\bcharg(?:e|ing)\b""", I),
        // Anchored like Japanese: "what time will we arrive" / "the time it takes" are not the clock.
        "DATE" to Regex("""^(?:what(?:'s|\s+is)\s+)?(?:the\s+|today's\s+)?(?:date|day)(?:\s+(?:is\s+it\s+)?today)?\??$|^what\s+day\s+is\s+(?:it|today)\b""", I),
        "TIME" to Regex("""^(?:what(?:'s|\s+is)\s+)?(?:the\s+)?time(?:\s+(?:is\s+it|now))?\??$|^what\s+time\s+is\s+it\b""", I),
    )
}

object StatusPhrasesZh : StatusPhrases {
    override fun clean(command: String) = command.trim().replace(Regex("""\s+"""), "").trimEnd('。', '！', '!')
    /** 「打开WLAN」「关闭蓝牙」「把音量调大」「静音」 */
    /** Also bare 「WiFi关掉」「蓝牙打开」「音量大一点」 (no question particle: the recogniser usually drops ？). */
    override val change = Regex("""^(?:请)?(?:打开|关闭|关掉|开启|启用|停用|切换|设置|设为|调高|调低|调大|调小|把|将|静音|取消静音|连接|断开)|(?:调|开|关)(?:高|低|大|小)(?:一点)?$|设置|(?:打开|关闭|关掉|关上|开启)$|(?:大|小)一点$""")
    override val arrival = Regex("""到|出发|回家|走""")
    override val question = Regex("""[？?]$|吗$|呢$|没有?$|多少|几点|几号|星期几|周几|状态|怎么样|如何|还剩|剩余|是不是|有没有|开着|关着|连着|连上|连接了|通吗|通不通|能不能上网|能上网""")
    override val keys: List<Pair<String, Regex>> = listOf(
        "WIFI" to Regex("""Wi-?Fi|WLAN|无线网络?|无线局域网""", RegexOption.IGNORE_CASE),
        "INTERNET" to Regex("""网络|上网|联网|互联网|网通|有网|没网|网速"""),
        "BLUETOOTH" to Regex("""蓝牙"""),
        "AIRPLANE" to Regex("""飞行模式"""),
        "MOBILE_DATA" to Regex("""移动数据|数据流量|蜂窝数据"""),
        "LOCATION" to Regex("""(?<!的)(?:定位|位置信息)|手机的(?:定位|位置信息)|GPS""", RegexOption.IGNORE_CASE),
        "DND" to Regex("""勿扰(?:模式)?"""),
        "RINGER" to Regex("""静音模式|振动模式|响铃模式"""),
        "VOLUME" to Regex("""音量"""),
        "BATTERY" to Regex("""电量|电池|充电"""),
        // Anchored: 「几点到」 (navigation) is not the clock.
        "DATE" to Regex("""^(?:今天)?(?:是)?(?:几号|几月几号|星期几|周几|什么日子|日期)"""),
        "TIME" to Regex("""^(?:现在)?(?:是)?(?:几点(?:了|钟)?|什么时间|时间)(?:了)?$"""),
    )
}
