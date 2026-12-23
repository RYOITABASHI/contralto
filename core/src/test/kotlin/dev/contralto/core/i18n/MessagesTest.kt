package dev.contralto.core.i18n

import dev.contralto.core.BrainRequest
import dev.contralto.core.PlanRequest
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.brain.BrainPrompt
import dev.contralto.core.brain.PlanPrompt
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MessagesTest {
    /** The Japanese texts are the ones Contralto always said (copied from the code before i18n). */
    @Test fun japaneseIsUnchanged() {
        val m = Messages.Ja
        assertEquals("何をするか聞き取れませんでした", m.notHeard)
        assertEquals("内部エラー", m.internalError)
        assertEquals("中止しました", m.stopped)
        assertEquals("エラー: IOException", m.error("IOException"))
        assertEquals("計算しました", m.calculated)
        assertEquals("答えは36です", m.answerIs("36"))
        assertEquals("表示が計算と合いません", m.calcMismatch)
        assertEquals("完了", m.done)
        assertEquals("ClickNode 失敗", m.execFailed("ClickNode"))
        assertEquals("安全のため実行しません。x", m.blockedForSafety("x"))
        assertEquals("確認手段がないため実行しません: x", m.noConfirmChannel("x"))
        assertEquals("x。実行しますか？", m.confirmQuestion("x"))
        assertEquals("取り消しました", m.declined)
        assertEquals("やめました", m.cancelled)
        assertEquals("どのアプリか分からなかったので、開きませんでした", m.whichAppUnclear)
        assertEquals("AI サーバーが設定されていません", m.noBrain)
        assertEquals("保護された画面なので読み取りません", m.secureScreen)
        assertEquals("読み取りました", m.readDone)
        assertEquals("入力しました", m.typed)
        assertEquals("回答しました", m.answered)
        assertEquals("8 手で終わりませんでした", m.maxSteps(8))
        assertEquals("AIサーバーに接続できません", m.brainUnreachable)
        assertEquals("同じ操作の繰り返しになったので止めました", m.stuck)
        assertEquals("途中の手順がうまくいかなかったので止めました", m.goalFailed)
        assertEquals("設定を変える操作になるので止めました", m.toggleRefused)
        assertEquals(" はい、か、いいえ、で答えてください。", m.answerYesNo)
        assertEquals("番号で答えてください。", m.answerByNumber)
        assertEquals("日付は 12月17日。これを使います", m.readBackText("date", " 12月17日 "))
        assertEquals("モデル名は A。画面と一致を確認できていませんが、これを使います", m.readBackText("model", "A", unverified = true))
    }

    /** Every reason the safety policy gives is worded in each language (the English code stays in the log). */
    @Test fun safetyReasonsFollowTheLanguage() {
        val reasons = listOf(
            "blocked app on screen: com.x (banking / payment / wallet / auth)", "blocked app: com.x (banking / payment / wallet / auth)",
            "only http(s) URLs can be opened", "secure screen: only Back / Home are allowed", "node 3 is not on the current screen",
            "submit (Enter) outside a URL / search field", "purchase / payment control: '購入'", "send / post control: '送信'",
            "save control: '保存'", "delete control: '削除'", "booking / sign-up control: '予約する'", "harness: com.x is outside the test apps",
        )
        for (r in reasons) assertTrue(SafetyReasons.parse(r) != SafetyReasons.Kind.Other, r)
        assertEquals(SafetyReasons.Kind.Send("送信"), SafetyReasons.parse("send / post control: '送信'"))
        assertEquals("「送信」を押すと送信・投稿になります。実行しますか？", Messages.Ja.confirmQuestion(Messages.Ja.safetyReason("send / post control: '送信'")))
        assertEquals("安全のため実行しません。「購入」は購入・支払いのボタンです", Messages.Ja.blockedForSafety(Messages.Ja.safetyReason("purchase / payment control: '購入'")))
        assertEquals("Tapping \"Send\" sends or posts something. Go ahead?", Messages.En.confirmQuestion(Messages.En.safetyReason("send / post control: 'Send'")))
        assertEquals("点“发送”会发送或发布内容。要执行吗？", Messages.Zh.confirmQuestion(Messages.Zh.safetyReason("send / post control: '发送'")))
        for (l in Lang.entries) for (r in reasons + "something new") {
            val s = Messages.of(l).safetyReason(r)
            assertTrue(s.isNotBlank() && !s.contains("control:") && !s.contains("banking /"), "$l $s")
        }
    }

    @Test fun everyLanguageHasEveryMessage() {
        for (l in Lang.entries) {
            val m = Messages.of(l)
            for (s in listOf(m.notHeard, m.done, m.stuck, m.answerIs("1"), m.confirmQuestion("r"), m.readBackText("date", "d"),
                m.recognizerFallback(Lang.EN, Lang.JA), m.voiceFallback(Lang.ZH), m.noSpeechModel(Lang.EN))) assertTrue(s.isNotBlank())
        }
        assertEquals("The answer is 36", Messages.En.answerIs("36"))
        assertEquals("The date is 12/17. Using it", Messages.En.readBackText("date", "12/17"))
        assertEquals("答案是36", Messages.Zh.answerIs("36"))
    }

    private val screen = ScreenSnapshot("com.android.settings", null, 1080, 2400, emptyList())

    @Test fun japanesePromptIsUnchangedOthersNameTheLanguage() {
        val ja = BrainRequest("Wi-Fiはオンになってる？", screen, null, emptyList())
        val legacy = "Command: Wi-Fiはオンになってる？\nHistory: (none)\nReply with the next action as one JSON object."
        assertEquals(legacy, BrainPrompt.taskText(ja))
        val en = BrainPrompt.taskText(ja.copy(command = "is Wi-Fi on?", language = "en"))
        assertTrue(en.contains("Reply language: English"), en)
        assertTrue(BrainPrompt.taskText(ja.copy(language = "zh")).contains("Simplified Chinese"))
        // The system prompt (KV-cached prefix) is the same for every language.
        assertFalse(BrainPrompt.system.contains("Reply language"))

        assertEquals("Command: x", PlanPrompt.user(PlanRequest("x")))
        assertEquals("Command: x\nWrite every goal in English.", PlanPrompt.user(PlanRequest("x", language = "en")))
    }
}
