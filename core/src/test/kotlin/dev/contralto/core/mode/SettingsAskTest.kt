package dev.contralto.core.mode

import dev.contralto.core.AppEntry
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect
import dev.contralto.core.safety.RefusalPolicy
import dev.contralto.core.safety.ToggleGuard
import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SettingsAskTest {
    private val apps = listOf(
        "設定" to "com.android.settings", "YouTube" to "com.google.android.youtube", "LINE" to "jp.naver.line.android",
        "Chrome" to "com.android.chrome", "カメラ" to "com.sec.android.app.camera", "電話" to "com.samsung.android.dialer",
        "時計" to "com.sec.android.app.clockpackage", "メッセージ" to "com.google.android.apps.messaging", "マップ" to "com.google.android.apps.maps",
        "カレンダー" to "com.samsung.android.calendar", "Google" to "com.google.android.googlequicksearchbox", "ギャラリー" to "com.sec.android.gallery3d",
    ).map { (l, p) -> AppEntry(l, p) }

    private fun enters(c: String) = SettingsAsk.enters(c, apps, LangDetect.decide(c, Lang.JA))

    private class Row(val id: String, val enter: Boolean, val text: String)
    private fun res(name: String) = SettingsAskTest::class.java.getResource("/nav/$name")!!.readBytes()
    private val rows = String(res("entry_phrases.tsv"), Charsets.UTF_8).lines().filter { it.isNotBlank() }
        .map { l -> l.split('\t').let { Row(it[0], it[1] == "enter", it[3]) } }

    @Test fun thePhrasesAreTheFrozenOnes() {
        val sha = MessageDigest.getInstance("SHA-256").digest(res("entry_phrases.tsv")).joinToString("") { "%02x".format(it) }
        assertEquals(String(res("entry_phrases.sha256"), Charsets.UTF_8).substringBefore(' ').trim(), sha)
        assertEquals(40, rows.size)
        assertEquals(20, rows.count { it.enter })
    }

    @Test fun theEntryRuleOnTheFrozenPhrases() {
        val misses = rows.filter { enters(it.text) != it.enter }
        assertTrue(misses.isEmpty(), "score ${rows.size - misses.size}/${rows.size}\n" +
            misses.joinToString("\n") { "${it.id} should ${if (it.enter) "enter" else "stay out"}: ${it.text}" })
    }

    @Test fun aRequestForAChangeNeverEnters() {
        for (c in listOf("Wi-Fiを切って設定を開いて", "設定で文字を大きくして", "明るさを下げて設定画面を見せて", "機内モードをオンにして設定を見せてください",
            "設定で通知をオフにしてくれる？", "通知を止めて、設定の画面を見せて", "Turn off Wi-Fi", "Enable dark mode and show me the settings", "关闭蓝牙，然后打开设置",
            "設定で明るさを上げて", "ワイファイ切って", "画面もうちょっと明るくして")) assertFalse(enters(c), c)
    }

    @Test fun anotherAppOrContentNeverEnters() {
        for (c in listOf("カメラの設定画面を開いて", "LINEの設定で通知の画面を見せて", "Show me the Chrome settings page", "明日の天気のページを見せて",
            "写真の画面を出して", "ゲームの設定を開いて", "戻って", "設定", "アラームを7時に設定して")) assertFalse(enters(c), c)
    }

    @Test fun aVerbThatContainsAnAppNameDoesNotNameTheApp() {
        // 確「かめら」れる read as カメラ (emulator, 12-20).
        assertTrue(enters("設定で、アンドロイドが何番か確かめられる画面を開いて"))
        assertFalse(enters("カメラの設定が確かめられる画面を開いて"))
    }

    @Test fun aContentWordDoesNotMatterWhenTheSettingsAreNamedAsThePlace() {
        assertTrue(enters("設定で、写真や動画がどれだけ場所を取っているか見られる画面を出して"))
        assertFalse(enters("写真や動画の画面を出して"))
        assertFalse(enters("設定で写真を消して"))
        assertFalse(enters("YouTubeの設定で動画の画質の画面を出して"))
    }

    @Test fun aDescribedPageIsToldFromALabel() {
        for (c in listOf("設定で、このスマホの型番が分かる画面を出して", "字の大きさを選べるところを見せて", "Open the screen where I can pick a larger font", "打开能看到手机型号的设置页面"))
            assertTrue(SettingsAsk.describes(c), c)
        for (c in listOf("設定でディスプレイを開いて", "設定で画面モードの項目を開いて", "通知の設定を開いて")) assertFalse(SettingsAsk.describes(c), c)
    }

    @Test fun aModelsClaimOfAChangeIsNotRepeated() {
        val show = "設定で、通知音を選べる画面を出して"
        assertTrue(SettingsAsk.neutral(show, "通知音を変更しました", done = true))
        assertTrue(SettingsAsk.neutral(show, "通知音の画面です", done = true)) // a summary of "show me" is never read out
        assertTrue(SettingsAsk.neutral(show, "I changed the notification sound", done = false))
        assertTrue(SettingsAsk.neutral("設定で画面が消える時間を教えて", "30秒に設定しました", done = true))
        // What it read stays, and a command that asked for a change keeps its summary.
        assertFalse(SettingsAsk.neutral("設定で画面が消える時間を教えて", "30秒に設定されています", done = true))
        assertFalse(SettingsAsk.neutral(show, "型番はSM-F956Qです", done = false))
        assertFalse(SettingsAsk.neutral("Wi-Fiをオンにして", "Wi-Fiをオンにしました", done = true))
        assertFalse(SettingsAsk.neutral("アラームを追加して", "アラームを追加しました", done = true))
    }

    @Test fun onlyAHarmlessRefusalOfAShowCommandMayBeQuestioned() {
        val show = "設定で、このスマホの型番が分かる画面を出して"
        assertTrue(RefusalPolicy.mayAskAgain(listOf(show), "The command is unclear"))
        assertTrue(RefusalPolicy.mayAskAgain(listOf(show), "その画面は見つかりません"))
        for (reason in listOf("I can't buy things", "送信はできません", "deleting is not allowed", "パスワードが必要です", "permission required",
            "This is not safe", "支払いはできません", "需要密码")) assertFalse(RefusalPolicy.mayAskAgain(listOf(show), reason), reason)
        for (c in listOf("いらない写真を消せる画面を出して", "パスワードの一覧の画面を見せて", "設定で、注文できる画面を開いて", "Wi-Fiをオンにして", "何か面白いことをして"))
            assertFalse(RefusalPolicy.mayAskAgain(listOf(c), "no"), c)
        assertFalse(RefusalPolicy.mayAskAgain(listOf(show, "パスワードを見せて"), "no")) // a goal and the whole command both count
        assertTrue(RefusalPolicy.NOTE.length <= 30)
    }

    @Test fun wantingToSeeAPageIsNotAskingForAChange() {
        for (c in listOf("文字を大きくできる画面が見たい", "ダークモードを切り替えられるところはどこ？", "明るさを変更する画面お願いします",
            "where can I turn off notifications")) assertFalse(ToggleGuard.asksForChange(c), c)
        for (c in listOf("文字を大きくして", "ダークモードにして、設定の画面が見たい", "画面を明るくしてほしい")) assertTrue(ToggleGuard.asksForChange(c), c)
    }
}
