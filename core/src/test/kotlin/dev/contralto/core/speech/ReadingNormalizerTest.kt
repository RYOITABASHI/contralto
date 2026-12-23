package dev.contralto.core.speech

import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.Messages
import kotlin.test.Test
import kotlin.test.assertEquals

/** The 38-case table of server/eval/tts/test_normalize.py (ja in basic mode there), plus Contralto's own replies. */
class ReadingNormalizerTest {
    private val ja = Lang.JA
    private val en = Lang.EN
    private val zh = Lang.ZH

    /** (lang, input, expected); jaFullNumbers = false (the default) is normalize.py's basic mode. */
    private val table = listOf(
        Triple(ja, "Wi-Fiはオンです", "ワイファイはオンです"),
        Triple(ja, "Chromeを開きました", "クロームを開きました"),
        Triple(ja, "YouTubeを全画面にしました", "ユーチューブを全画面にしました"),
        Triple(ja, "Bluetoothはオフです", "ブルートゥースはオフです"),
        Triple(ja, "LINEでメッセージを送りますか？", "ラインでメッセージを送りますか？"),
        Triple(ja, "Shizukuが起動していません", "シズクが起動していません"),
        Triple(ja, "example.comを開きます", "イグザンプルドットコムを開きます"),
        Triple(ja, "「送信」を押すと送信・投稿になります。実行しますか？", "送信を押すと送信、投稿になります。実行しますか？"),
        Triple(ja, "モデル名はSM-F956Q。これを使います", "モデル名はエス・エム・エフ・キュー・ゴー・ロク・キュー。これを使います"),
        Triple(ja, "現在は10:05です", "現在は10時5分です"),
        Triple(ja, "現在は10:00です", "現在は10時です"),
        Triple(ja, "答えは1,234です", "答えは1234です"),
        Triple(ja, "空き容量は3.2GBです", "空き容量は三点二ギガバイトです"),
        Triple(ja, "応答に1.4秒かかりました", "応答に一点四秒かかりました"),
        Triple(ja, "300m先を右です", "300メートル先を右です"),
        Triple(ja, "バッテリーは85%です", "バッテリーは85パーセントです"),
        Triple(ja, "到着は12時45分、あと3.2キロです", "到着は12時45分、あと三点二キロです"),
        Triple(ja, "新宿駅へのナビを開始しますか？", "新宿駅へのナビを開始しますか？"),
        Triple(en, "It's 12:30.", "It's twelve thirty."),
        Triple(en, "It's 10:05.", "It's ten oh five."),
        Triple(en, "That took 1.4 seconds.", "That took one point four seconds."),
        Triple(en, "3.2 GB free.", "three point two gigabytes free."),
        Triple(en, "Turn right in 300 m.", "Turn right in three hundred meters."),
        Triple(en, "Battery is at 85%.", "Battery is at eighty five percent."),
        Triple(en, "You have 2 events on December 18.", "You have two events on December eighteenth."),
        Triple(en, "Opening example.com.", "Opening example dot com."),
        Triple(en, "The model name is SM-F956Q.", "The model name is S M F nine five six Q."),
        Triple(en, "WLAN is on", "W L A N is on"),
        Triple(zh, "答案是36", "答案是三十六"),
        Triple(zh, "现在是12点30分", "现在是十二点三十分"),
        Triple(zh, "现在是10:05", "现在是十点五分"),
        Triple(zh, "电量85%", "电量百分之八十五"),
        Triple(zh, "12月18日有2个日程", "十二月十八日有两个日程"),
        Triple(zh, "前方300米右转", "前方三百米右转"),
        Triple(zh, "用时1.4秒", "用时一点四秒"),
        Triple(zh, "正在打开example.com", "正在打开example点com"),
        Triple(zh, "前方1005米", "前方一千零五米"),
        Triple(zh, "已打开Chrome", "已打开Chrome"),
    )

    @Test fun referenceTable() {
        assertEquals(38, table.size)
        val bad = table.mapNotNull { (l, i, e) ->
            val got = ReadingNormalizer.normalize(i, l)
            if (got == e) null else "$l: $i -> $got (want $e)"
        }
        assertEquals(emptyList(), bad)
    }

    @Test fun numberWords() {
        assertEquals("三十六", ReadingNormalizer.jaInt(36))
        assertEquals("千二百三十四", ReadingNormalizer.jaInt(1234))
        assertEquals("一万五", ReadingNormalizer.jaInt(10005))
        assertEquals("二千二十六", ReadingNormalizer.jaInt(2026))
        assertEquals("十", ReadingNormalizer.zhInt(10))
        assertEquals("十二", ReadingNormalizer.zhInt(12))
        assertEquals("一百零五", ReadingNormalizer.zhInt(105))
        assertEquals("一百一十", ReadingNormalizer.zhInt(110))
        assertEquals("一千零五", ReadingNormalizer.zhInt(1005))
        assertEquals("一万零五", ReadingNormalizer.zhInt(10005))
        assertEquals("forty five", ReadingNormalizer.enInt(45))
        assertEquals("one thousand two hundred thirty four", ReadingNormalizer.enInt(1234))
        assertEquals("eighteenth", ReadingNormalizer.enOrdinal(18))
        assertEquals("twenty first", ReadingNormalizer.enOrdinal(21))
        assertEquals("thirtieth", ReadingNormalizer.enOrdinal(30))
        // too long for words: left as digits
        assertEquals("12345678901234567890", ReadingNormalizer.numberWords("12345678901234567890", ja))
    }

    @Test fun japaneseFullNumbersOption() {
        val n = { s: String -> ReadingNormalizer.normalize(s, ja, jaFullNumbers = true) }
        assertEquals("十二月十八日の予定は二件です", n("12月18日の予定は2件です"))
        assertEquals("空き容量は三点二ギガバイトです", n("空き容量は3.2GBです"))
        assertEquals("到着は十二時四十五分、あと三点二キロです", n("到着は12時45分、あと3.2キロです"))
        assertEquals("現在は十時五分です", n("現在は10:05です"))
        assertEquals("バッテリーは八十五パーセントです", n("バッテリーは85パーセントです".replace("パーセント", "%")))
        // model codes stay spelled digit by digit, not as one number
        assertEquals("モデル名はエス・エム・エフ・キュー・ゴー・ロク・キュー。これを使います", n("モデル名はSM-F956Q。これを使います"))
    }

    @Test fun theJapaneseVoiceSaysTheNameInKatakana() {
        assertEquals("コントラルトを止めました", ReadingNormalizer.normalize("Contraltoを止めました", ja))
        assertEquals("コントラルト 聞き取り中", ReadingNormalizer.normalize("Contralto 聞き取り中", ja))
        // Normalizer off (Speaker): only the name is rewritten.
        assertEquals("Shizuku の許可がありません（コントラルト に許可を与えてください）",
            ReadingNormalizer.appName("Shizuku の許可がありません（Contralto に許可を与えてください）", ja))
        assertEquals("コントラルトは", ReadingNormalizer.appName("CONTRALTOは", ja))
        assertEquals("contraltos", ReadingNormalizer.appName("contraltos", ja))
        assertEquals("Contralto does not operate banking apps", ReadingNormalizer.normalize("Contralto does not operate banking apps", en))
        assertEquals("Contralto: running", ReadingNormalizer.appName("Contralto: running", en))
    }

    @Test fun contraltoReplies() {
        val j = Messages.of(ja)
        val e = Messages.of(en)
        val z = Messages.of(zh)
        val n = { s: String, l: Lang -> ReadingNormalizer.normalize(s, l) }
        assertEquals("答えは1234です", n(j.answerIs("1,234"), ja))
        assertEquals("答えは三点五です", n(j.answerIs("3.5"), ja))
        assertEquals("The answer is forty two", n(e.answerIs("42"), en))
        assertEquals("答案是一千二百三十四", n(z.answerIs("1,234"), zh))
        assertEquals("モデル名は エス・エム・エフ・キュー・ゴー・ロク・キュー。これを使います", n(j.readBackText("model", "SM-F956Q"), ja))
        assertEquals("https://example.com を開きます".let { n(it, ja) }, "イグザンプルドットコム を開きます")
        assertEquals("Opening example dot com", n("Opening https://example.com", en))
        assertEquals("ワイファイをオンにしました", n("Wi-Fiをオンにしました", ja))
        assertEquals("ブルートゥースをオフにしました", n("Bluetoothをオフにしました", ja))
        assertEquals("マップとユーチューブを2画面にしました", n("マップとYouTubeを2画面にしました", ja))
        assertEquals("到着は12時45分、あと三点二キロです", n("到着は12:45、あと3.2キロです", ja))
        assertEquals("現在は10時5分です", n("現在は10:05です", ja))
        assertEquals("Arriving at twelve forty five, three point two kilometers to go.", n("Arriving at 12:45, 3.2 km to go.", en))
        assertEquals("预计十二点四十五分到达,还有三点二公里", n("预计12点45分到达，还有3.2公里", zh))
    }

    /** The AI server's voice (MioTTS) keeps quote brackets; everything else is normalized as usual. */
    @Test fun keepQuotesForTheRemoteVoice() {
        val k = { s: String -> ReadingNormalizer.normalize(s, ja, keepQuotes = true) }
        assertEquals("ラインで田中さんに「今から行きます」と送りますか？", k("LINEで田中さんに「今から行きます」と送りますか？"))
        assertEquals("「送信」を押すと送信、投稿になります。実行しますか？", k("「送信」を押すと送信・投稿になります。実行しますか？"))
        assertEquals("「到着は12時45分」と送りました", k("「到着は12:45」と送りました"))
        // the default (system voice) still removes them, and dropQuotes gives the same text as the default
        assertEquals("ラインで田中さんに今から行きますと送りますか？", ReadingNormalizer.normalize("LINEで田中さんに「今から行きます」と送りますか？", ja))
        assertEquals(ReadingNormalizer.normalize("「送信」を押すと送信・投稿になります。", ja),
            ReadingNormalizer.dropQuotes(k("「送信」を押すと送信・投稿になります。")))
    }

    @Test fun textWithoutNumbersOrLatinIsUnchanged() {
        for (l in Lang.entries) {
            val m = Messages.of(l)
            for (s in listOf(m.notHeard, m.stopped, m.calculated, m.calcMismatch, m.done)) {
                val want = if (l == ja) s else java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
                assertEquals(want, ReadingNormalizer.normalize(s, l), "$l: $s")
            }
        }
        assertEquals("やめました", ReadingNormalizer.normalize("やめました", ja))
        assertEquals("已停止", ReadingNormalizer.normalize("已停止", zh))
        assertEquals("Cancelled", ReadingNormalizer.normalize("Cancelled", en))
    }
}
