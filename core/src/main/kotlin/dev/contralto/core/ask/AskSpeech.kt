package dev.contralto.core.ask

import dev.contralto.core.i18n.Lang
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.TextStyle
import java.util.Locale

/** The fixed sentences around a value. Of what a model writes only [told] is spoken, after the checks of [MailByScreen]. */
sealed class AskSpeech(private val today: LocalDate, home: ZoneId) {
    /** "Japan time" is only said on a phone that is set to it. */
    protected val japan = home == Zones.TOKYO
    abstract val start: String
    abstract val stillWorking: String
    abstract val needsServer: String
    abstract val noApp: String
    abstract val serverFailed: String
    abstract val gaveUp: String
    abstract val screenChanged: String
    abstract val notUnderstood: String
    abstract val composing: String
    abstract val notAList: String
    abstract val secure: String
    abstract val declined: String
    abstract val unclearChoice: String
    abstract val openedUnread: String
    abstract val weekdayWrong: String
    abstract val cancelWords: String
    abstract val unverifiedNumber: String
    abstract val removedPassage: String
    abstract val calendarNotToEnd: String
    abstract val searchInUse: String
    abstract val newerUnchecked: String
    abstract val undatedLeft: String
    abstract val calendarLimit: String
    /** The text of a mail never came. */
    abstract val notLoaded: String
    abstract val zoneUnclear: String
    /** The company named in the question does not occur in the source. */
    abstract fun companyNotSeen(name: String): String
    abstract fun blockedRow(word: String?): String
    abstract fun nothing(mail: Boolean, calendar: Boolean): String
    abstract fun noEvents(first: LocalDate, last: LocalDate): String
    /** [text] as the model put it, after its checks. [from]: blank when it is not certain whose mail it is. */
    abstract fun told(text: String, from: String, sent: LocalDate?): String
    abstract fun quote(text: String, more: Boolean, from: String, sent: LocalDate?): String
    abstract fun event(f: AskField, value: String, e: EventRow): String
    abstract fun eventList(es: List<EventRow>, more: Int): String
    abstract fun which(options: List<String>): String
    abstract fun option(e: EventRow): String
    abstract fun mayOpen(row: String): String
    abstract fun resolved(day: LocalDate): String
    abstract fun homeTime(at: LocalDateTime): String
    protected abstract fun monthDay(d: LocalDate): String
    protected abstract fun withYear(d: LocalDate): String

    /** The year is spoken when it is not the current one. */
    fun day(d: LocalDate): String = if (d.year == today.year) monthDay(d) else withYear(d)
    protected abstract val masks: Map<Private, String>

    /** Marks of masked private data as spoken words. */
    fun unmask(text: String): String = masks.entries.fold(text.replace(MailCleaner.CUT, " ")) { t, (p, s) -> t.replace(p.mark, s) }.replace(Regex("\\s+"), " ").trim()

    /** A name, subject or title written by somebody else, as it may be spoken: no passages for an assistant, no private numbers or links, short. */
    fun safe(text: String, max: Int, show: Set<Private> = emptySet()): String =
        unmask(MailCleaner.mask(MailCleaner.removeAddressed(text.split('\n')).first.joinToString(" "), show)).take(max).trim()

    /** Written times made easier to speak; the numbers stay as they are. */
    open fun say(value: String): String = unmask(value)

    private class Ja(today: LocalDate, home: ZoneId) : AskSpeech(today, home) {
        override val start = "メールと予定を調べます。20秒ほどかかることがあります。"
        override val stillWorking = "まだ調べています。"
        override val needsServer = "メールや予定の質問には、ChatGPTか、設定したAIサーバーへの接続が必要です。今は使えません。"
        override val noApp = "メールアプリかカレンダーアプリが設定されていないか、開けませんでした。"
        override val serverFailed = "AIサーバーから答えがなく、調べられませんでした。"
        override val gaveUp = "調べましたが、確かな答えを見つけられませんでした。"
        override val screenChanged = "読んでいる途中で画面が変わったので、やめました。"
        override val notUnderstood = "アプリの画面を読み取れませんでした。"
        override val composing = "作成画面か、書きかけかもしれない入力欄が開いているので、触らずにやめました。"
        override val notAList = "カレンダーが一覧の表示ではないので、予定を読み取れませんでした。スケジュール表示にしてください。"
        override val secure = "保護された画面なので、読み取れませんでした。"
        override val declined = "メールを開かずにやめました。"
        override val unclearChoice = "どれのことか分からなかったので、やめました。"
        override val openedUnread = "未読のメールを開いたので、既読になっています。"
        override val weekdayWrong = "メールの日付と曜日が合っていないので、確かめてください。"
        override val cancelWords = "このメールには、中止や延期の言葉があります。"
        override val unverifiedNumber = "メールに書かれているもので、正しいかは確かめていません。"
        override val removedPassage = "AIに向けた文があったので、その部分は使っていません。"
        override val calendarNotToEnd = "予定の一覧は、最後までは読めていません。"
        override val searchInUse = "メールやカレンダーの検索欄に入力の途中の文字があるので、触らずにやめました。検索を閉じてから、もう一度聞いてください。"
        override val newerUnchecked = "同じやり取りの新しいメールまでは、確かめられていません。"
        override val undatedLeft = "日付の見えない予定が、ほかにあります。"
        override val calendarLimit = "予定は、31日先までを調べました。"
        override fun companyNotSeen(name: String) = "ただし、「$name」の名前は見当たらないので、同じ名前の別の人かもしれません。"
        override val notLoaded = "開いても本文が出てこないメールがありました。アプリで確かめてください。"
        override val zoneUnclear = "時刻はメールに書かれたとおりで、どの地域の時刻かは確かめられていません。"
        override fun blockedRow(word: String?) = "「${word ?: "支払い"}」という言葉を含むメールなので、安全のため開きませんでした。アプリで確かめてください。"
        override fun noEvents(first: LocalDate, last: LocalDate) = "カレンダーには、${day(first)}${if (last > first) "から${day(last)}まで" else ""}の予定はありません。"
        override fun nothing(mail: Boolean, calendar: Boolean) = (if (mail && calendar) "メールとカレンダーを" else if (calendar) "カレンダーを" else "メールを") + "探しましたが、見つかりませんでした。"
        private fun source(from: String, sent: LocalDate?) = (sent?.let { day(it) + "の" } ?: "") + (if (from.isBlank()) "" else from(from) + "の") + "メール"
        private fun from(f: String) = if (Regex("(?:さん|様|株式会社|[a-z])$", RegexOption.IGNORE_CASE).containsMatchIn(f)) f else "${f}さん"
        private fun label(f: AskField) = when (f) { AskField.PLACE -> "場所は"; else -> "日時は" }
        override fun told(text: String, from: String, sent: LocalDate?) = "${source(from, sent)}によると、${say(text).trimEnd('。')}。"
        override fun quote(text: String, more: Boolean, from: String, sent: LocalDate?) = "${source(from, sent)}には、こう書いてあります。「${unmask(text)}」" + if (more) "。続きがあります。" else "。"
        override fun event(f: AskField, value: String, e: EventRow) = "カレンダーによると、${e.title.take(40)}の${label(f)}${say(value)}です。"
        private fun line(e: EventRow) = (e.day?.let { day(it) + "、" } ?: "日付は見えません、") + say(e.time) + "、" + e.title.take(40) + if (e.place.isBlank()) "" else "、${e.place.take(40)}"
        override fun eventList(es: List<EventRow>, more: Int) = "カレンダーの予定です。" + es.joinToString("。") { line(it) } + "。" + if (more > 0) "ほかに${more}件あります。" else ""
        override fun which(options: List<String>) = "いくつかあります。どれですか。" + options.mapIndexed { i, o -> "${i + 1}番、$o" }.joinToString("。") + "。"
        override fun option(e: EventRow) = line(e)
        override fun mayOpen(row: String) = "「${safe(row, 60)}」のメールを開いて読みます。いいですか。"
        override fun resolved(day: LocalDate) = "つまり${day(day)}です。"
        override fun homeTime(at: LocalDateTime) = "${if (japan) "日本時間" else "この端末の時間"}では${day(at.toLocalDate())}${at.hour}時${if (at.minute > 0) "${at.minute}分" else ""}です。"
        override fun monthDay(d: LocalDate) = "${d.monthValue}月${d.dayOfMonth}日${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.JAPANESE)}"
        override fun withYear(d: LocalDate) = "${d.year}年${monthDay(d)}"
        override val masks = mapOf(Private.PHONE to "、電話番号は省略、", Private.LINK to "、リンクは省略、", Private.ADDRESS to "、メールアドレスは省略、", Private.ACCOUNT to "、口座番号は省略、")
        override fun say(value: String): String {
            var t = unmask(value)
            t = Regex("\\(\\s*([月火水木金土日])(?:曜日?)?(?:[・/]?祝)?\\s*\\)").replace(t) { it.groupValues[1] + "曜日 " }
            t = Regex("(?<!\\d)(\\d{1,2})/(\\d{1,2})(?![\\d/])").replace(t) { "${it.groupValues[1]}月${it.groupValues[2]}日" }
            t = Regex("(\\d{1,2}):(\\d{2})").replace(t) { m -> m.groupValues[1].toInt().toString() + "時" + m.groupValues[2].toInt().let { if (it > 0) "${it}分" else "" } }
            return Regex("(?<=[時分日])\\s*[〜~\\-–]\\s*(?=\\d)").replace(t, "から").replace(Regex("\\s+"), " ").trim()
        }
    }

    private class En(today: LocalDate, home: ZoneId) : AskSpeech(today, home) {
        override val start = "Checking your mail and calendar. This can take about 20 seconds."
        override val stillWorking = "Still looking."
        override val needsServer = "Questions about mail and calendar need ChatGPT or the AI server you set up. It is not available now."
        override val noApp = "No mail or calendar app is set, or it could not be opened."
        override val serverFailed = "The AI server did not answer, so I could not look it up."
        override val gaveUp = "I looked, but did not find a reliable answer."
        override val screenChanged = "The screen changed while I was reading, so I stopped."
        override val notUnderstood = "I could not read the app's screen."
        override val composing = "A text field that may hold a draft is open there, so I left it alone and stopped."
        override val notAList = "The calendar is not showing a list, so I could not read the events. Please switch it to the schedule view."
        override val secure = "That screen is protected, so I could not read it."
        override val declined = "I did not open the mail."
        override val unclearChoice = "I could not tell which one you meant, so I stopped."
        override val openedUnread = "I opened an unread mail, so it is now marked as read."
        override val weekdayWrong = "The date and the weekday in the mail do not match, so please check."
        override val cancelWords = "This mail talks about a cancellation or postponement."
        override val unverifiedNumber = "That is what the mail says; I have not checked it."
        override val removedPassage = "Part of the mail was addressed to an AI, so I left it out."
        override val calendarNotToEnd = "I did not read the event list to its end."
        override val searchInUse = "Something is being typed in the app's search, so I left it alone. Please close the search and ask again."
        override val newerUnchecked = "I did not check the newer mails of that thread."
        override val undatedLeft = "There are other events whose date I could not see."
        override val calendarLimit = "I looked at the next 31 days."
        override fun companyNotSeen(name: String) = "But I did not see the name \"$name\" there, so it may be another person of that name."
        override val notLoaded = "The text of a mail did not load. Please check it in the app."
        override val zoneUnclear = "The time is as written in the mail; I could not tell which time zone it is in."
        override fun blockedRow(word: String?) = "The mail contains the word \"${word ?: "payment"}\", so for safety I did not open it. Please check it in the app."
        override fun noEvents(first: LocalDate, last: LocalDate) = "Your calendar has nothing ${if (last > first) "from ${day(first)} to ${day(last)}" else "for ${day(first)}"}."
        override fun nothing(mail: Boolean, calendar: Boolean) = "I looked in your ${if (mail && calendar) "mail and calendar" else if (calendar) "calendar" else "mail"}, but found nothing."
        private fun source(from: String, sent: LocalDate?) = "the mail" + (if (from.isBlank()) "" else " from $from") + (sent?.let { " of ${day(it)}" } ?: "")
        override fun told(text: String, from: String, sent: LocalDate?) = "According to ${source(from, sent)}: ${say(text).trimEnd('.')}."
        private fun label(f: AskField) = when (f) { AskField.PLACE -> "the place is "; else -> "the time is " }
        override fun quote(text: String, more: Boolean, from: String, sent: LocalDate?) = "${source(from, sent).replaceFirstChar { it.uppercase() }} says: \"${unmask(text)}\"" + if (more) " There is more." else ""
        override fun event(f: AskField, value: String, e: EventRow) = "According to your calendar, for ${e.title.take(60)} ${label(f)}${say(value)}."
        private fun line(e: EventRow) = (e.day?.let { day(it) + ", " } ?: "date not visible, ") + e.time + ", " + e.title.take(60) + if (e.place.isBlank()) "" else ", ${e.place.take(60)}"
        override fun eventList(es: List<EventRow>, more: Int) = "From your calendar: " + es.joinToString(". ") { line(it) } + "." + if (more > 0) " And $more more." else ""
        override fun which(options: List<String>) = "There are several. Which one? " + options.mapIndexed { i, o -> "Number ${i + 1}: $o" }.joinToString(". ") + "."
        override fun option(e: EventRow) = line(e)
        override fun mayOpen(row: String) = "I would open this mail to read it: \"${safe(row, 80)}\". OK?"
        override fun resolved(day: LocalDate) = "That is ${day(day)}."
        override fun homeTime(at: LocalDateTime) = "In ${if (japan) "Japan" else "your phone's"} time that is ${day(at.toLocalDate())}, ${at.hour}:${at.minute.toString().padStart(2, '0')}."
        override fun monthDay(d: LocalDate) = "${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.ENGLISH)}, ${d.month.getDisplayName(TextStyle.FULL, Locale.ENGLISH)} ${d.dayOfMonth}"
        override fun withYear(d: LocalDate) = "${monthDay(d)}, ${d.year}"
        override val masks = mapOf(Private.PHONE to "(phone number left out)", Private.LINK to "(link left out)", Private.ADDRESS to "(mail address left out)", Private.ACCOUNT to "(account number left out)")
    }

    private class Zh(today: LocalDate, home: ZoneId) : AskSpeech(today, home) {
        override val start = "正在查看邮件和日程，可能需要20秒左右。"
        override val stillWorking = "还在查找。"
        override val needsServer = "查询邮件和日程需要连接 ChatGPT 或您设置的AI服务器，现在无法使用。"
        override val noApp = "没有设置邮件或日历应用，或者无法打开。"
        override val serverFailed = "AI服务器没有回应，无法查询。"
        override val gaveUp = "查过了，但没有找到可靠的答案。"
        override val screenChanged = "读取时画面变了，已经停止。"
        override val notUnderstood = "无法读取应用的画面。"
        override val composing = "有可能正在编辑的输入框开着，没有操作，已经停止。"
        override val notAList = "日历不是列表显示，无法读取日程。请切换到日程视图。"
        override val secure = "画面受保护，无法读取。"
        override val declined = "没有打开邮件。"
        override val unclearChoice = "不清楚您指的是哪一个，已经停止。"
        override val openedUnread = "打开了未读邮件，所以它已变为已读。"
        override val weekdayWrong = "邮件里的日期和星期不一致，请确认。"
        override val cancelWords = "这封邮件提到了取消或延期。"
        override val unverifiedNumber = "这是邮件里写的，没有核实过。"
        override val removedPassage = "邮件中有写给AI的内容，那部分没有使用。"
        override val calendarNotToEnd = "日程列表没有读到最后。"
        override val searchInUse = "应用的搜索框里有正在输入的文字，没有操作。请关闭搜索后再问一次。"
        override val newerUnchecked = "没能确认同一会话中更新的邮件。"
        override val undatedLeft = "另外还有看不到日期的日程。"
        override val calendarLimit = "查了今后31天的日程。"
        override fun companyNotSeen(name: String) = "不过没有看到“$name”这个名字，可能是同名的另一个人。"
        override val notLoaded = "有一封邮件的正文没有显示出来，请在应用中确认。"
        override val zoneUnclear = "时间是邮件里写的，不清楚是哪个时区。"
        override fun blockedRow(word: String?) = "邮件含有“${word ?: "支付"}”这个词，为了安全没有打开。请在应用中确认。"
        override fun noEvents(first: LocalDate, last: LocalDate) = "日历上${day(first)}${if (last > first) "到${day(last)}" else ""}没有日程。"
        override fun nothing(mail: Boolean, calendar: Boolean) = "查了${if (mail && calendar) "邮件和日历" else if (calendar) "日历" else "邮件"}，没有找到。"
        private fun source(from: String, sent: LocalDate?) = from + (sent?.let { day(it) } ?: "") + "的邮件"
        override fun told(text: String, from: String, sent: LocalDate?) = "根据${source(from, sent)}，${say(text).trimEnd('。')}。"
        private fun label(f: AskField) = when (f) { AskField.PLACE -> "地点是"; else -> "时间是" }
        override fun quote(text: String, more: Boolean, from: String, sent: LocalDate?) = "${source(from, sent)}里写着：“${unmask(text)}”。" + if (more) "后面还有内容。" else ""
        override fun event(f: AskField, value: String, e: EventRow) = "根据日历，${e.title.take(40)}的${label(f)}${say(value)}。"
        private fun line(e: EventRow) = (e.day?.let { day(it) + "，" } ?: "看不到日期，") + e.time + "，" + e.title.take(40) + if (e.place.isBlank()) "" else "，${e.place.take(40)}"
        override fun eventList(es: List<EventRow>, more: Int) = "日历上的日程：" + es.joinToString("。") { line(it) } + "。" + if (more > 0) "另外还有${more}个。" else ""
        override fun which(options: List<String>) = "有好几个，是哪一个？" + options.mapIndexed { i, o -> "第${i + 1}个，$o" }.joinToString("。") + "。"
        override fun option(e: EventRow) = line(e)
        override fun mayOpen(row: String) = "要打开这封邮件来读：“${safe(row, 60)}”。可以吗？"
        override fun resolved(day: LocalDate) = "也就是${day(day)}。"
        override fun homeTime(at: LocalDateTime) = "${if (japan) "日本时间" else "手机的时间"}是${day(at.toLocalDate())}${at.hour}点${if (at.minute > 0) "${at.minute}分" else ""}。"
        override fun monthDay(d: LocalDate) = "${d.monthValue}月${d.dayOfMonth}日${d.dayOfWeek.getDisplayName(TextStyle.FULL, Locale.SIMPLIFIED_CHINESE)}"
        override fun withYear(d: LocalDate) = "${d.year}年${monthDay(d)}"
        override val masks = mapOf(Private.PHONE to "（电话号码省略）", Private.LINK to "（链接省略）", Private.ADDRESS to "（邮箱地址省略）", Private.ACCOUNT to "（账号省略）")
    }

    fun trouble(e: SourceException): String = when (e.trouble) {
        Trouble.SCREEN_CHANGED -> screenChanged
        Trouble.NOT_UNDERSTOOD -> notUnderstood
        Trouble.COMPOSING -> composing
        Trouble.SEARCH_IN_USE -> searchInUse
        Trouble.NOT_A_LIST -> notAList
        Trouble.SECURE -> secure
        Trouble.ROW_BLOCKED -> blockedRow(e.word)
        Trouble.ROW_DECLINED -> declined
        Trouble.NO_APP -> noApp
    }

    companion object {
        const val NAME = 40
        fun of(lang: Lang, today: LocalDate = LocalDate.now(), home: ZoneId = ZoneId.systemDefault()): AskSpeech =
            when (lang) { Lang.JA -> Ja(today, home); Lang.EN -> En(today, home); Lang.ZH -> Zh(today, home) }
    }
}
