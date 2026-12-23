package dev.contralto.core.rules.phrases

import dev.contralto.core.i18n.Lang

/** Settings pages by name, per language ([dev.contralto.core.mode.SettingsPages.parse]). */
interface SettingsPagesTable {
    /** The page as spoken; [settingsNamed]: the command says "settings" (or "… screen"), so short generic words count. */
    data class Spoken(val name: String, val settingsNamed: Boolean)

    /** Page key ([dev.contralto.core.mode.SettingsPages.Page] name) → its name pattern (whole name; first match wins). */
    val pages: List<Pair<String, Regex>>
    /** Null: not an "open a settings page" request (or a change request). */
    fun spoken(command: String): Spoken?

    companion object {
        fun of(lang: Lang): SettingsPagesTable = when (lang) {
            Lang.JA -> SettingsPagesJa
            Lang.EN -> SettingsPagesEn
            Lang.ZH -> SettingsPagesZh
        }
    }
}

object SettingsPagesEn : SettingsPagesTable {
    private val I = RegexOption.IGNORE_CASE
    override val pages: List<Pair<String, Regex>> = listOf(
        "DATE" to Regex("""date(?:\s+(?:and|&)\s+time)?|time(?:\s+and\s+date)?""", I),
        "ACCESSIBILITY" to Regex("""accessibility""", I),
        "AIRPLANE" to Regex("""(?:airplane|aeroplane|flight)\s+mode""", I),
        "DND" to Regex("""do\s+not\s+disturb|dnd""", I),
        "MOBILE_DATA" to Regex("""(?:mobile|cellular)(?:\s+(?:data|networks?))?""", I),
        "WIFI" to Regex("""wi-?fi|wlan|wireless(?:\s+network)?""", I),
        "BLUETOOTH" to Regex("""bluetooth""", I),
        "LOCATION" to Regex("""location|gps""", I),
        "DISPLAY" to Regex("""display|screen|brightness""", I),
        "SOUND" to Regex("""sounds?(?:\s+and\s+vibration)?|ringtones?|volume""", I),
        "BATTERY" to Regex("""battery""", I),
        "NOTIFICATIONS" to Regex("""notifications?""", I),
        "APPS" to Regex("""apps?|applications?""", I),
        "STORAGE" to Regex("""storage""", I),
        "LANGUAGE" to Regex("""languages?(?:\s+and\s+input)?""", I),
    )
    private val OPEN = Regex("""^(?:please\s+)?(?:open|show(?:\s+me)?|go\s+to|bring\s+up|take\s+me\s+to)\s+(?:the\s+|my\s+)?""", I)
    private val LEAD = Regex("""^settings?\s+(?:for|of)\s+(?:the\s+)?""", I)
    private val IN_SETTINGS = Regex("""\s+(?:in|on)\s+(?:the\s+)?settings(?:\s+app)?$""", I)
    private val TAIL = Regex("""\s+(?:settings?|screen|page|menu)$""", I)
    private val CHANGE = Regex("""\b(?:turn|switch|enable|disable|on|off|up|down|increase|decrease|raise|lower|set|change|mute)\b""", I)

    override fun spoken(command: String): SettingsPagesTable.Spoken? {
        val c = command.trim().replace(Regex("""\s+"""), " ").trimEnd('.', '!', '?').trim()
        val open = OPEN.find(c) ?: return null
        var obj = c.substring(open.range.last + 1)
        if (CHANGE.containsMatchIn(obj)) return null
        var named = false
        LEAD.find(obj)?.let { obj = obj.substring(it.range.last + 1); named = true }
        IN_SETTINGS.find(obj)?.let { obj = obj.substring(0, it.range.first); named = true }
        TAIL.find(obj)?.let { obj = obj.substring(0, it.range.first); named = true }
        return SettingsPagesTable.Spoken(obj.trim(), named)
    }
}

object SettingsPagesZh : SettingsPagesTable {
    override val pages: List<Pair<String, Regex>> = listOf(
        "DATE" to Regex("""日期(?:和|与)?时间|日期|时间"""),
        "ACCESSIBILITY" to Regex("""无障碍|辅助功能"""),
        "AIRPLANE" to Regex("""飞行模式"""),
        "DND" to Regex("""勿扰(?:模式)?"""),
        "MOBILE_DATA" to Regex("""移动数据|移动网络|蜂窝(?:数据|网络)?"""),
        "WIFI" to Regex("""Wi-?Fi|WLAN|无线网络?|无线局域网""", RegexOption.IGNORE_CASE),
        "BLUETOOTH" to Regex("""蓝牙"""),
        "LOCATION" to Regex("""定位|位置(?:信息)?|GPS""", RegexOption.IGNORE_CASE),
        "DISPLAY" to Regex("""显示(?:和亮度)?|屏幕|亮度"""),
        "SOUND" to Regex("""声音(?:和振动)?|铃声|音量"""),
        "BATTERY" to Regex("""电池|电量"""),
        "NOTIFICATIONS" to Regex("""通知"""),
        "APPS" to Regex("""应用(?:程序)?|应用管理"""),
        "STORAGE" to Regex("""存储(?:空间)?"""),
        "LANGUAGE" to Regex("""语言(?:和输入法)?"""),
    )
    private val OPEN = Regex("""^(?:请)?(?:帮我)?(?:打开|进入|显示|去|开)(?:一下)?""")
    private val LEAD = Regex("""^设置(?:里|中|里面)?的?""")
    private val TAIL = Regex("""的?(?:设置|界面|页面)$""")
    private val CHANGE = Regex("""开启|关闭|关掉|调|切换|改""")

    /** 「打开WLAN」 is a toggle in Chinese: a page only with 设置 / 界面 named (「打开WLAN设置」「打开设置里的蓝牙」). */
    override fun spoken(command: String): SettingsPagesTable.Spoken? {
        val c = command.trim().replace(Regex("""\s+"""), "").trimEnd('。', '！', '!', '？', '?')
        val open = OPEN.find(c) ?: return null
        var obj = c.substring(open.range.last + 1)
        if (CHANGE.containsMatchIn(obj)) return null
        var named = false
        LEAD.find(obj)?.let { obj = obj.substring(it.range.last + 1); named = true }
        TAIL.find(obj)?.let { obj = obj.substring(0, it.range.first); named = true }
        return if (named) SettingsPagesTable.Spoken(obj, true) else null
    }
}
