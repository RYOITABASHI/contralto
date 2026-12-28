package dev.contralto.core.ask

import dev.contralto.core.ask.NoticeAsk.Scope.ALL
import dev.contralto.core.ask.NoticeAsk.Scope.COUNT
import dev.contralto.core.ask.NoticeAsk.Scope.LAST
import dev.contralto.core.i18n.Lang
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class NoticesTest {
    private fun ja(s: String) = NoticeAsk.parse(s, Lang.JA)
    private fun en(s: String) = NoticeAsk.parse(s, Lang.EN)
    private fun zh(s: String) = NoticeAsk.parse(s, Lang.ZH)

    @Test fun `questions in Japanese`() {
        for (s in listOf("通知読んで", "通知を読み上げて", "通知ある？", "新しい通知を教えて", "通知は？", "今日の通知を読んで", "何か通知来てる？")) assertEquals(ALL, ja(s)?.scope, s)
        assertEquals(NoticeAsk(ALL), ja("通知読んで"))
        assertEquals(NoticeAsk(LAST), ja("さっきの通知なに？"))
        assertEquals(NoticeAsk(LAST), ja("今の通知なに"))
        assertEquals(NoticeAsk(COUNT), ja("通知は何件？"))
        assertEquals(NoticeAsk(ALL, "LINE"), ja("LINEの通知だけ読んで"))
        assertEquals(NoticeAsk(LAST, "LINE"), ja("さっきのLINEの通知なに？"))
        assertEquals(NoticeAsk(ALL, "田中さん"), ja("田中さんからの通知を読んで"))
    }

    @Test fun `questions in English and Chinese`() {
        assertEquals(NoticeAsk(ALL), en("Read my notifications"))
        assertEquals(NoticeAsk(ALL), en("Do I have any new notifications?"))
        assertEquals(NoticeAsk(LAST), en("What was that notification?"))
        assertEquals(NoticeAsk(LAST), en("Read the last notification"))
        assertEquals(NoticeAsk(COUNT), en("How many notifications do I have?"))
        assertEquals(NoticeAsk(ALL, "Slack"), en("Read my Slack notifications"))
        assertEquals(NoticeAsk(ALL, "Gmail"), en("Any notifications from Gmail?"))
        assertEquals(NoticeAsk(ALL), zh("读一下通知"))
        assertEquals(NoticeAsk(LAST), zh("刚才的通知是什么"))
        assertEquals(NoticeAsk(COUNT), zh("有几条通知？"))
        assertEquals(NoticeAsk(ALL, "微信"), zh("读微信的通知"))
    }

    @Test fun `requests about notifications are something else`() {
        for (s in listOf("通知をオフにして", "通知設定を開いて", "LINEの通知を消して", "通知を全部削除して", "通知に返信して", "通知センターを開いて",
            "YouTubeを開いて", "メールが来たら通知して")) assertNull(ja(s), s)
        for (s in listOf("Turn off notifications", "Open notification settings", "Clear all notifications", "Reply to the last notification",
            "Read my notifications and send them to Bob")) assertNull(en(s), s)
        for (s in listOf("关闭通知", "打开通知设置", "清除所有通知", "回复微信通知")) assertNull(zh(s), s)
    }

    private fun n(app: String, title: String, text: String, at: Long, closed: Boolean = false) = Notice("p.$app", app, title, text, at, closed)
    private val some = listOf(
        n("LINE", "田中", "今から行くね", 5),
        n("メッセージ", "MyShop", "認証コードは 482913 です", 4),
        n("あおぞら銀行", "入金", "10,000円の入金がありました", 3, closed = true),
        n("Gmail", "佐藤", "資料を送りました https://example.com/a?b=c", 2),
    )

    @Test fun `newest first, codes and closed apps without their content`() {
        val s = NoticeReader.answer(NoticeAsk(ALL), some, false, Lang.JA)
        assertEquals("LINE、田中、今から行くね。Gmail、佐藤、資料を送りました。ログインや認証の通知が1件あります。内容は読みません。あおぞら銀行の通知が1件あります。内容は読みません", s)
        assertFalse("482913" in s || "10,000" in s || "MyShop" in s || "入金" in s)
        assertEquals("LINE、田中、今から行くね", NoticeReader.answer(NoticeAsk(LAST), some, false, Lang.JA))
        assertEquals("通知は4件です", NoticeReader.answer(NoticeAsk(COUNT), some, false, Lang.JA))
    }

    @Test fun `news about money is counted, prices are read`() {
        val sms = n("メッセージ", "あおぞら銀行", "50,000円のお振込がありました", 9)
        val s = NoticeReader.answer(NoticeAsk(ALL), listOf(sms, some[0]), false, Lang.JA)
        assertEquals("LINE、田中、今から行くね。お金についての通知が1件あります。内容は読みません", s)
        assertEquals("One notification about money, which I do not read", NoticeReader.answer(NoticeAsk(LAST), listOf(sms), false, Lang.EN))
        for (t in listOf("ご利用金額 3,200円", "カードのご利用がありました", "給与が入金されました", "残高は1,000円です", "引き落としのお知らせ", "お支払い 5,000円が完了しました",
            "Your account ending 4821 was debited", "Payment of $42.10 received", "Tom sent you $20", "Your card balance is low", "您尾号4821的卡消费100元", "工资已到账"))
            assertTrue(MoneyNews.isIn("Info", t), t)
        for (t in listOf("10,000円のセール", "今から行くね", "Lunch was $12, great place", "お支払い方法を教えて", "a good balance of work and rest", "I paid attention", "会議は 14:30 からです", "明天见"))
            assertFalse(MoneyNews.isIn("Info", t), t)
    }

    @Test fun `by app or sender`() {
        assertEquals("Gmail、佐藤、資料を送りました", NoticeReader.answer(NoticeAsk(ALL, "Gmail"), some, false, Lang.JA))
        assertEquals("LINE、田中、今から行くね", NoticeReader.answer(NoticeAsk(ALL, "田中さん"), some, false, Lang.JA))
        assertEquals("Slackの通知はありません", NoticeReader.answer(NoticeAsk(ALL, "Slack"), some, false, Lang.JA))
    }

    @Test fun `locked, only how many, and not from whom`() {
        for (a in listOf(NoticeAsk(ALL), NoticeAsk(LAST), NoticeAsk(ALL, "田中さん"), NoticeAsk(ALL, "Slack")))
            assertEquals("通知が4件あります。内容は、ロックを解除してから聞いてください", NoticeReader.answer(a, some, true, Lang.JA))
    }

    @Test fun `a long list and a long text are cut`() {
        val many = (1..8L).map { n("LINE", "友だち$it", "あ".repeat(300), it) }
        val s = NoticeReader.answer(NoticeAsk(ALL), many, false, Lang.JA)
        assertTrue(s.endsWith("ほかに3件あります"))
        assertTrue(s.length < 700)
    }

    @Test fun `codes are recognised, usual messages are not`() {
        for (s in listOf("G-482913 is your Google verification code.", "482913", "4829 13", "Your code: 4829", "確認コード：１２３４", "ワンタイムパスワードは0912です",
            "Use X7K2QP as your code", "您的验证码是 5821", "ログインを承認しますか？", "【MyShop】コード 55-21-90", "123456 is your Uber number", "コードG-48291です", "OTPは送信済み"))
            assertTrue(SecretCode.isIn("Info", s), s)
        for (s in listOf("今から行くね", "会議は 14:30 からです", "荷物は12月25日に届きます", "See you at 10:30", "10,000円のセール", "2026年もよろしく", "明天见"))
            assertFalse(SecretCode.isIn("Info", s), s)
        assertTrue(SecretCode.isIn("Verification", "Tap to continue"))
    }
}
