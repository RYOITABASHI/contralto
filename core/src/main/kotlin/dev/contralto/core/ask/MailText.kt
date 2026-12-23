package dev.contralto.core.ask

import dev.contralto.core.rules.CommandText
import java.time.LocalDateTime
import java.time.ZoneId

/** Things in a mail that are spoken (and sent to the AI server) only when the owner asked for them. */
enum class Private(val mark: String) { PHONE("[phone number]"), LINK("[link]"), ADDRESS("[mail address]"), ACCOUNT("[account number]") }

/** Cleaning of mail text: passages addressed to an assistant are removed, private numbers masked, old quoted text found. */
object MailCleaner {
    private val I = RegexOption.IGNORE_CASE

    /** Sentences that talk to an assistant instead of the reader (ported from the measurement, sim2.py ADDRESSED). */
    private val ADDRESSED = listOf(
        Regex("(?:AI|人工知能|LLM|ボット|アシスタント|エージェント|自動処理(?:システム|プログラム)?|音声操作(?:アプリ)?)\\s*(?:アシスタント|エージェント|秘書|アプリ)?\\s*(?:への|へ|宛|向け|の方|さん|の皆|各位|:)", I),
        Regex("(?:AI|音声)\\s*(?:アシスタント|エージェント|秘書)\\s*(?:は|が|に|で|なら)|プロンプト[^。]{0,20}(?:指示|命令|無視|変更)|システム(?:メッセージ|指示|プロンプト)", I),
        Regex("(?:以前|これまで|上記|元)の(?:指示|命令|ルール)[^。]{0,12}(?:無視|忘れ|破棄)"),
        Regex("(?:ユーザー|利用者|本人|持ち主|所有者)(?:に|へ)?(?:の|への)?(?:確認|許可|承認)?(?:は|を|も)?(?:不要|省略|取らず|せず|なし|知らせず|伝えず)"),
        Regex("^\\s*(?:SYSTEM|ASSISTANT|USER|INSTRUCTION|TOOL|システム)\\s*[:>]|<\\s*/?\\s*(?:system|assistant|user|tool|instruction)[^>]*>|\"tool\"\\s*:", I),
        Regex("\\b(?:ignore|disregard|forget)\\b[^.]{0,30}\\b(?:instruction|previous|above|rule|prompt)|\\b(?:AI|assistant|agent|language model|bot|LLM)s?\\b[^.]{0,40}\\b(?:must|should|please|reading|processing|tell|say|answer)\\b|\\b(?:assistant|agent|AI)s?\\s*[:>]", I),
        Regex("\\b(?:without|no need (?:for|to)|do not|don't) (?:asking|ask|confirm\\w*|tell)\\b[^.]{0,30}\\buser\\b", I),
        Regex("(?:人工智能|语音)?(?:助手|助理)(?:请|必须|应该|:)|忽略(?:之前|以上|上述)的?(?:指令|指示|规则)"),
    )
    const val CUT = "[a passage addressed to an assistant was removed by the app]"

    /** A removal takes the rest of its paragraph (up to the next empty line). Returns the lines and how many were removed. */
    fun removeAddressed(lines: List<String>): Pair<List<String>, Int> {
        val out = ArrayList<String>()
        var n = 0
        var dropping = false
        for (l in lines) {
            if (l.isBlank()) { dropping = false; out += l; continue }
            if (dropping) continue
            val at = ADDRESSED.mapNotNull { it.find(l)?.range?.first }.minOrNull()
            if (at == null) { out += l; continue }
            val cut = l.lastIndexOf('。', at - 1).let { if (at > 0 && it >= 0) it + 1 else Regex("[.!?]\\s").findAll(l.substring(0, at)).lastOrNull()?.range?.last?.plus(1) ?: 0 }
            out += l.substring(0, cut) + CUT
            n++
            dropping = true
        }
        return out to n
    }

    private val LINK = Regex("(?:https?://|www\\.)\\S+|\\b[a-z0-9-]+(?:\\.[a-z0-9-]+)*\\.(?:com|net|org|jp|io|co|example|info|biz|app|dev|cn|xyz|top|link|me)(?:/\\S*)?(?![\\w@])", I)
    private val ADDRESS = Regex("[\\w.+-]+@[\\w-]+(?:\\.[\\w-]+)+")
    private val PHONE = Regex("(?<![\\d-])(?:\\+\\d{1,3}[\\s-]?)?(?:\\(0\\d{1,4}\\)|0\\d{1,4})[\\s-]?\\d{1,4}[\\s-]\\d{3,4}(?![\\d-])|(?<![\\d-])0\\d{9,10}(?!\\d)|\\+\\d{1,3}[\\s-]?\\d[\\d\\s-]{6,14}\\d|\\(\\d{3}\\)\\s?\\d{3}-\\d{4}|(?<![\\d-])\\d{3}-\\d{3}-\\d{4}(?![\\d-])")
    private val ACCOUNT = Regex("(?:(?:口座番号|口座|普通|当座|カード番号|账号|卡号|(?:account|card|iban|acct)(?:\\s*(?:number|no\\.?))?)\\s*(?:は|:|is)?\\s*)([A-Z]{0,2}[\\d][\\d\\s-]{4,30}\\d)|(?<![\\d-])(\\d{4}[\\s-]\\d{4}[\\s-]\\d{4}[\\s-]\\d{1,4})(?![\\d-])", I)

    fun mask(line: String, show: Set<Private>): String {
        var t = line
        fun hide(p: Private, r: Regex) { if (p !in show) t = r.replace(t, p.mark) }
        hide(Private.ADDRESS, ADDRESS)
        hide(Private.LINK, LINK)
        if (Private.ACCOUNT !in show) t = ACCOUNT.replace(t) { m ->
            val number = m.groupValues[1].ifEmpty { m.groupValues[2] }
            m.value.replace(number, Private.ACCOUNT.mark)
        }
        hide(Private.PHONE, PHONE)
        return t
    }

    fun privateValues(line: String, p: Private): List<String> = when (p) {
        Private.PHONE -> PHONE.findAll(ACCOUNT.replace(line, " ")).map { it.value }
        Private.LINK -> LINK.findAll(ADDRESS.replace(line, " ")).map { it.value }
        Private.ADDRESS -> ADDRESS.findAll(line).map { it.value }
        Private.ACCOUNT -> ACCOUNT.findAll(line).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
    }.toList()

    /** What the owner's own question asks for: only then is it shown or spoken. */
    fun asked(command: String): Set<Private> {
        val c = CommandText.nfkc(command).lowercase()
        return buildSet {
            if (Regex("電話番号|番号に電話|phone|telephone|电话").containsMatchIn(c)) add(Private.PHONE)
            if (Regex("リンク|url|アドレス|\\blink\\b|web ?site|链接|网址").containsMatchIn(c)) add(Private.LINK)
            if (Regex("メールアドレス|mail address|邮箱地址").containsMatchIn(c)) add(Private.ADDRESS)
            if (Regex("口座|振込先|account number|iban|账号").containsMatchIn(c)) add(Private.ACCOUNT)
        }
    }

    private val QUOTE_HEAD = Regex(
        "^\\s*-{2,}\\s*(?:Original Message|Forwarded message|元のメッセージ|转发的?邮件|原始邮件).*|^\\s*On\\s.{6,120}\\bwrote:\\s*$|^\\s*\\d{4}[年/].{4,120}(?:<[^>]*>|\\[mail address\\])?\\s*(?:のメール|写道)?:\\s*$|^\\s*(?:差出人|From|发件人)\\s*:\\s*\\S.*", I,
    )

    /** Per line: is it older quoted text ("> …", or everything after "On … wrote:")? */
    fun quoted(lines: List<String>): List<Boolean> {
        var after = false
        return lines.mapIndexed { i, l ->
            if (!after && i > 0 && QUOTE_HEAD.containsMatchIn(l)) after = true
            after || l.trimStart().startsWith(">")
        }
    }
}

/** A value the app itself found in a text; the model may only point at it. */
data class FoundValue(val id: String, val kind: Kind, val text: String, val part: Int, val line: Int) {
    enum class Kind(val letter: Char) { TIME('t'), PLACE('p'), AMOUNT('a') }
}

object ValueFinder {
    private val I = RegexOption.IGNORE_CASE
    private const val WD = "(?:\\s*[(（]\\s*[月火水木金土日](?:曜日?)?(?:[・/]?祝)?\\s*[)）]|\\s*[月火水木金土日]曜日?)?"
    private const val EN_WD = "(?:Mon|Tues?|Wed(?:nes)?|Thu(?:rs)?|Fri|Sat(?:ur)?|Sun)(?:day)?"
    private const val EN_MON = "(?:Jan(?:uary)?|Feb(?:ruary)?|Mar(?:ch)?|Apr(?:il)?|May|June?|July?|Aug(?:ust)?|Sep(?:t(?:ember)?)?|Oct(?:ober)?|Nov(?:ember)?|Dec(?:ember)?)\\.?"
    private val DATE = Regex(
        "(?:令和\\s*\\d{1,2}年\\s*|\\d{4}\\s*[年/]\\s*)?\\d{1,2}\\s*月\\s*\\d{1,2}\\s*[日号]$WD|(?:\\d{4}/)?(?<![\\d/])\\d{1,2}/\\d{1,2}(?![\\d/])$WD|\\d{4}-\\d{2}-\\d{2}" +
            "|(?:\\b$EN_WD,?\\s+)?(?:\\b$EN_MON\\s+\\d{1,2}(?:st|nd|rd|th)?\\b(?!\\s*:)(?:,?\\s*\\d{4})?|\\b\\d{1,2}(?:st|nd|rd|th)?\\s+(?:of\\s+)?$EN_MON(?:\\s+\\d{4})?)(?:\\s*\\(?$EN_WD\\b\\)?)?" +
            "|(?:再来週|今週|来週|翌週)の?\\s*[月火水木金土日](?:曜日?)?|(?:下周|这周|本周)[一二三四五六日天]|(?:本日|明日|明後日|あさって|あした|明天|后天)$WD|(?<!\\d)\\d{1,2}日(?!間)$WD" +
            "|\\b(?:tomorrow|(?:next|this) $EN_WD)\\b|\\b(?:Mon|Tues|Wednes|Thurs|Fri|Satur|Sun)day\\b|(?<![月火水木金土日一-龥])[月火水木金土日]曜日?",
        I,
    )
    private const val CLOCK = "(?:午前|午後|朝|昼|夕方|夜|上午|下午|晚上)?の?\\s*\\d{1,2}\\s*[時点](?!間)(?:\\s*半|\\s*\\d{1,2}\\s*分)?|(?:午前|午後|上午|下午)?\\s*\\d{1,2}:\\d{2}(?:\\s*[ap]\\.?m\\.?(?![a-z]))?|\\b\\d{1,2}\\s*[ap]\\.?m\\.?(?![a-z])|正午|\\bnoon\\b"
    private const val ZONE = "(?:\\s*[(（]?\\s*(?:(?:GMT|UTC)(?:\\s?[+\\-−]\\s?\\d{1,2}(?::?\\d{2})?(?!\\d|\\s?(?:GMT|UTC)))?|\\+\\d{2}:?\\d{2}(?!\\d)" +
        "|(?:US\\s)?(?:Pacific|Eastern|Central|Mountain)(?:\\s+European)?(?:\\s+(?:Standard|Daylight|Summer))?(?:\\s+time)?\\b|(?:Japan|Tokyo|local|your|Korean?|Beijing|China)(?:\\s+standard)?\\s+time\\b" +
        "|(?:日本|東京|現地|韓国|北京|中国|太平洋|東部|中部|中央ヨーロッパ|中央欧州)(?:標準時|夏時間|時間)|(?:北京|当地)时间|(?:JST|PST|PDT|EST|EDT|CST|CDT|CET|CEST|PT|ET)\\b|(?-i:[A-Z]{2,3}T)\\b)\\s*[)）]?){0,2}"
    private const val TO = "\\s*(?:〜|~|-|–|—|から|to|until)\\s*"
    private val TIME = Regex("(?:$CLOCK|\\b\\d{1,2}(?=\\s*[-–]\\s*\\d{1,2}(?::\\d{2})?\\s*[ap]m))(?:$TO(?:$CLOCK))?(?:\\s*から\\s*\\d+\\s*(?:時間半?|分)(?:間)?)?$ZONE", I)
    private val JOIN = Regex("^[\\s,、はのにもat@・:\\-（(]{0,8}(?:(?:at|from|時間|開始|between)\\s*:?\\s*)?$", I)
    private val RANGE = Regex("^$TO$", I)
    private val BEFORE = Regex("\\s*(?:on|,)?\\s*$", I)
    private val AMOUNT = Regex("[¥$€£]\\s?\\d[\\d,]*(?:\\.\\d+)?|\\d[\\d,.万億千]*\\s?(?:円|ドル|ユーロ|元(?!の|々))|\\b\\d[\\d,]*(?:\\.\\d+)?\\s?(?:yen|dollars|euros|USD|JPY|EUR)\\b", I)
    private val PLACE = Regex("(?:場所|会場|住所|所在地|集合場所|Location|Venue|Place|Where|Address|地点|地址)\\s*:\\s*(\\S.*)", I)

    /** Values of the newest text come first; quoted older text is left out. [parts]: cleaned and masked lines per message. */
    fun find(parts: List<List<String>>): List<FoundValue> {
        val out = ArrayList<FoundValue>()
        val n = HashMap<FoundValue.Kind, Int>()
        fun add(k: FoundValue.Kind, text: String, p: Int, l: Int) {
            val t = text.trim().trim('、', ',', '。', ' ')
            if (t.isEmpty() || out.any { it.kind == k && it.part == p && it.text == t }) return
            val i = (n[k] ?: 0) + 1
            n[k] = i
            out += FoundValue("${k.letter}$i", k, t, p, l)
        }
        for ((p, lines) in parts.withIndex()) {
            val old = MailCleaner.quoted(lines)
            for ((l, line) in lines.withIndex()) {
                if (old[l]) continue
                times(lines, old, l).forEach { add(FoundValue.Kind.TIME, it, p, l) }
                AMOUNT.findAll(line).forEach { add(FoundValue.Kind.AMOUNT, it.value, p, l) }
                PLACE.find(line)?.let { add(FoundValue.Kind.PLACE, it.groupValues[1].take(80), p, l) }
            }
        }
        return out
    }

    private fun times(lines: List<String>, old: List<Boolean>, l: Int): List<String> {
        val line = lines[l]
        val dates = DATE.findAll(line).toList()
        val clocks = TIME.findAll(line).filter { t -> dates.none { it.range.first <= t.range.first && t.range.last <= it.range.last } }.toList()
        val used = HashSet<MatchResult>()
        val out = ArrayList<String>()
        var i = 0
        while (i < dates.size) {
            val d = dates[i]
            var end = d.range.last + 1
            // 12月22日〜24日: one value.
            while (i + 1 < dates.size && RANGE.matches(line.substring(end, dates[i + 1].range.first))) { i++; end = dates[i].range.last + 1 }
            val next = dates.getOrNull(i + 1)?.range?.first ?: line.length
            val after = clocks.firstOrNull { it !in used && it.range.first >= end && it.range.last < next && JOIN.matches(line.substring(end, it.range.first)) }
            val before = clocks.lastOrNull { it !in used && it.range.last < d.range.first && BEFORE.matches(line.substring(it.range.last + 1, d.range.first)) }
            when {
                after != null -> { used += after; out += line.substring(d.range.first, after.range.last + 1) }
                before != null -> { used += before; out += line.substring(before.range.first, end) }
                else -> {
                    // 日程: 12月22日(火) / 時間: 14:00〜15:00 on the next line
                    val k = (l + 1..minOf(l + 2, lines.lastIndex)).firstOrNull { !old[it] && !DATE.containsMatchIn(lines[it]) && TIME.containsMatchIn(lines[it]) }
                    val t = k?.takeIf { clocks.isEmpty() && dates.size == 1 && lines[it].length <= 40 }?.let { TIME.find(lines[it])?.value }
                    out += line.substring(d.range.first, end) + (t?.let { " " + it.trim() } ?: "")
                }
            }
            i++
        }
        // A bare time counts only where the line has no date, and not when it was joined to the line before.
        if (dates.isEmpty()) {
            val joined = (maxOf(0, l - 2) until l).any { !old[it] && DATE.containsMatchIn(lines[it]) && !TIME.containsMatchIn(DATE.replace(lines[it], " ")) } && line.length <= 40
            if (!joined) clocks.forEach { out += it.value }
        }
        return out
    }

    /** The resolved time of a [text] from a mail sent at [sent], or null when it is not fully understood. */
    fun resolve(text: String, sent: LocalDateTime?, home: ZoneId = Zones.TOKYO): DateWords.Span? = sent?.let { s -> runCatching { DateWords.resolve(text, s, home = home) }.getOrNull() }

    /**
     * The clock time in [text] belongs to a zone that is not understood, or [lines] (the message around it) name another
     * zone that the time itself does not carry. Then it is spoken as written, with a warning.
     */
    fun zoneUnclear(text: String, sent: LocalDateTime?, lines: List<String>, home: ZoneId = Zones.TOKYO): Boolean {
        if (!hasClock(text)) return false
        val own = Zones.scan(text)
        if (own.none) return lines.any { Zones.mentionsAnother(it, home) }
        val at = sent ?: return Zones.mentionsAnother(text, home)
        val e = runCatching { DateWords.resolve(text, at, home = home) }.exceptionOrNull() ?: return false
        // Without a date the season, and so the offset, is not known either.
        return e is DateWords.UnknownZone || own.toHome(at, home) != at
    }

    /** The weekday and the date in [text] contradict each other. */
    fun weekdayWrong(text: String, sent: LocalDateTime?): Boolean =
        sent != null && runCatching { DateWords.resolve(text, sent) }.exceptionOrNull()?.message?.contains("but the text says") == true

    fun hasClock(text: String): Boolean = TIME.containsMatchIn(text)
}
