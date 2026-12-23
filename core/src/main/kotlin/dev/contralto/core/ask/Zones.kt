package dev.contralto.core.ask

import dev.contralto.core.rules.CommandText
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset

/**
 * Time zones named in a mail. Regions follow their real rules (summer time included); a fixed abbreviation must agree
 * with the season of its region. Everything else (CST, IST, BST, "local time", unknown letters) is reported as not
 * understood: the time is then spoken as written, never converted by guess.
 */
internal object Zones {
    val TOKYO: ZoneId = ZoneId.of("Asia/Tokyo")
    private val I = RegexOption.IGNORE_CASE

    /** [summer]: the name is only right in summer (true) or outside it (false); null = it names the region or a fixed offset. */
    private data class Rule(val zone: ZoneId, val summer: Boolean? = null)

    private val LA = ZoneId.of("America/Los_Angeles")
    private val DENVER = ZoneId.of("America/Denver")
    private val CHICAGO = ZoneId.of("America/Chicago")
    private val NY = ZoneId.of("America/New_York")
    private val PARIS = ZoneId.of("Europe/Paris")

    /** "UTC+1", "(GMT+09:00)", "14:00+09:00", "14:00 -0500". Not "9:00 UTC-10:00 UTC", which is a range. */
    private val OFFSET = Regex("\\b(?:GMT|UTC)\\s?([+-])\\s?(\\d{1,2})(?::?(\\d{2}))?(?!\\d|\\s?(?:GMT|UTC))|(?<=\\d)\\s?(\\+)(\\d{2}):?(\\d{2})(?!\\d)|(?<=\\d)\\s(-)(0\\d|1[0-2])([03]0)(?!\\d)", I)

    private val NAMED: List<Pair<Regex, Rule>> = listOf(
        "central european (?:standard )?time|\\bCET\\b" to Rule(PARIS, false),
        "central european summer time|\\bCEST\\b|中央(?:ヨーロッパ|欧州)夏時間" to Rule(PARIS, true),
        "central european\\b|中央(?:ヨーロッパ|欧州)(?:標準)?(?:時間|時)?" to Rule(PARIS),
        "pacific standard time|\\bPST\\b|太平洋標準時" to Rule(LA, false), "pacific daylight time|\\bPDT\\b|太平洋夏時間" to Rule(LA, true),
        "\\b(?:US )?pacific\\b(?: time)?|\\bPT\\b|太平洋(?:時間|時)" to Rule(LA),
        "mountain daylight time|\\bMDT\\b" to Rule(DENVER, true), "\\bmountain time\\b" to Rule(DENVER),
        "central standard time" to Rule(CHICAGO, false), "central daylight time|\\bCDT\\b" to Rule(CHICAGO, true),
        "\\b(?:US )?central time\\b|(?<=\\d |[ap]m )central\\b|(?:米国)?中部時間" to Rule(CHICAGO),
        "eastern standard time|\\bEST\\b|東部標準時" to Rule(NY, false), "eastern daylight time|\\bEDT\\b|東部夏時間" to Rule(NY, true),
        "\\b(?:US )?eastern\\b(?! european)(?: time)?|\\bET\\b|東部(?:時間|時)" to Rule(NY),
        "\\bJST\\b|日本(?:標準)?時間|日本標準時|東京時間|\\b(?:japan|tokyo)(?: standard)? time\\b" to Rule(TOKYO),
        "\\bKST\\b|韓国時間|\\bkorea(?:n)?(?: standard)? time\\b" to Rule(ZoneId.of("Asia/Seoul")),
        "北京(?:时间|時間)|中国(?:标准时间|時間)|\\b(?:beijing|china)(?: standard)? time\\b" to Rule(ZoneId.of("Asia/Shanghai")),
        "\\bSGT\\b" to Rule(ZoneId.of("Asia/Singapore")), "\\bHKT\\b" to Rule(ZoneId.of("Asia/Hong_Kong")),
        "\\b(?:GMT|UTC)\\b|協定世界時" to Rule(ZoneOffset.UTC),
    ).map { (p, r) -> Regex(p, I) to r }

    private val UNKNOWN_WORDS = Regex("現地時間|当地时间|現地時刻|\\b(?:local|your|my|our) time\\b|eastern european(?: time)?|british summer time", I)
    /** Letters after a clock that look like a zone ("14:00 XYT", "2pm (IST)"). Capitals only. */
    private val UNKNOWN_LETTERS = Regex("(?<=\\d|\\d ?[AaPp][Mm]|時|分|半|点)\\s?\\(?\\s?(?!OCT\\b|SAT\\b|SEPT\\b|NEXT\\b|TEXT\\b|MEET\\b)([A-Z]{2,3}T)\\b")

    /** [rest]: the text without its zone words. */
    class Scan internal constructor(val rest: String, private val rules: Set<Any>, private val unknown: Boolean) {
        val none: Boolean get() = rules.isEmpty() && !unknown

        /** [local], written in the named zone, as a time of [home]; null when the zone is not certain. */
        fun toHome(local: LocalDateTime, home: ZoneId): LocalDateTime? {
            if (unknown) return null
            if (rules.isEmpty()) return local
            val zones = rules.map { it as Rule }
            if (zones.map { it.zone }.toSet().size > 1) return null
            val at = local.atZone(zones[0].zone)
            if (zones.any { r -> r.summer != null && r.summer != r.zone.rules.isDaylightSavings(at.toInstant()) }) return null
            return at.withZoneSameInstant(home).toLocalDateTime()
        }
    }

    fun scan(text: String): Scan {
        var t = CommandText.nfkc(text).replace('−', '-')
        val rules = LinkedHashSet<Any>()
        var bad = false
        t = OFFSET.replace(t) { m ->
            val g = m.groupValues
            val sign = g[1] + g[4] + g[7]
            val h = (g[2] + g[5] + g[8]).toInt(); val min = (g[3] + g[6] + g[9]).toIntOrNull() ?: 0
            if (h > 14 || min > 59) bad = true else rules += Rule(ZoneOffset.ofTotalSeconds((if (sign == "-") -1 else 1) * (h * 3600 + min * 60)))
            " "
        }
        for ((p, r) in NAMED) t = p.replace(t) { rules += r; " " }
        t = UNKNOWN_WORDS.replace(t) { bad = true; " " }
        t = UNKNOWN_LETTERS.replace(t) { bad = true; " " }
        return Scan(t, rules, bad)
    }

    private val MENTION = Regex(
        "\\b(?:pacific|eastern|central|mountain|central european)(?: standard| daylight| summer)? time\\b|(?:太平洋|東部|中部|中央ヨーロッパ|中央欧州)(?:標準時|夏時間|時間)|現地時間|当地时间|\\b(?:local|your) time\\b|\\btime zone\\b|タイムゾーン|时区|北京(?:时间|時間)|\\b(?:GMT|UTC)\\b" +
            "|\\b(?-i:PST|PDT|EST|EDT|CST|CDT|MST|MDT|CET|CEST|BST|IST|AEST|AEDT|NZST|NZDT|SGT|HKT|KST)\\b", I,
    )

    /** Does [line] name a zone that may differ from [home]? */
    fun mentionsAnother(line: String, home: ZoneId): Boolean {
        if (!MENTION.containsMatchIn(CommandText.nfkc(line))) return false
        val s = scan(line)
        val noon = LocalDateTime.of(2026, 1, 15, 12, 0)
        return s.none || s.toHome(noon, home) != noon
    }
}
