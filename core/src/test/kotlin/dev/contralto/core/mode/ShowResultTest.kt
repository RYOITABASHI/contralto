package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ShowResultTest {
    @Test fun theWholeUtteranceIsTheRequest() {
        for (s in listOf("表で見せて", "表に出して", "結果を見せて", "さっきの結果を表で見せてください", "画面に出して", "それを前に出して。")) assertTrue(ShowResult.asked(s, Lang.JA), s)
        for (s in listOf("Show me", "show it", "Show me the results.", "Show me on screen", "bring it to the front", "show me, please")) assertTrue(ShowResult.asked(s, Lang.EN), s)
        for (s in listOf("显示结果", "让我看看", "放到前台")) assertTrue(ShowResult.asked(s, Lang.ZH), s)
    }

    /** What a recognizer writes for 「表で見せて」 (heard on the phone: it went to the model as a question about a table). */
    @Test fun aSlightlyMisheardRequestIsStillTheRequest() {
        for (s in listOf("表見せて", "表を見せて", "表に見せて", "おもてでみせて", "表 で 見せて", "じゃあ表で見せて", "見せて", "その結果を表で見せて", "検索結果を見せて", "表で見せてもらえる?", "前に出して")) assertTrue(ShowResult.asked(s, Lang.JA), s)
    }

    @Test fun aCommandThatShowsSomethingElseIsNot() {
        for (s in listOf("地図を見せて", "表でマップを見せて", "出して", "表示して", "電卓の計算履歴を見せて", "表を作って", "前の写真を見せて", "写真を画面に出して", "")) assertFalse(ShowResult.asked(s, Lang.JA), s)
        for (s in listOf("show me the map", "show me cafes near Tokyo Station", "show", "bring up settings", "")) assertFalse(ShowResult.asked(s, Lang.EN), s)
        for (s in listOf("显示地图", "看看天气")) assertFalse(ShowResult.asked(s, Lang.ZH), s)
    }
}
