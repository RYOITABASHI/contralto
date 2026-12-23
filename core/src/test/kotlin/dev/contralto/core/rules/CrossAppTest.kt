package dev.contralto.core.rules

import dev.contralto.core.AppEntry
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class CrossAppTest {
    private val apps = listOf(
        AppEntry("設定", "com.android.settings"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("時計", "com.sec.android.app.clockpackage"),
        AppEntry("電卓", "com.sec.android.app.popupcalculator"),
        AppEntry("カレンダー", "com.samsung.android.calendar"),
        AppEntry("Gmail", "com.google.android.gm"),
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube", "com.example.youtube.tv"),
    )

    @Test fun twoAppsAreCrossApp() {
        assertTrue(CrossApp.isCrossApp("設定の端末情報でモデル名を見て、Chromeのアドレス欄に入力して", apps))
        assertTrue(CrossApp.isCrossApp("Gmailのメールを読んでカレンダーに追加して", apps))
        assertTrue(CrossApp.isCrossApp("example.comのページタイトルをクロームで見て電卓で文字数を…", apps))
    }

    @Test fun oneAppIsNot() {
        assertFalse(CrossApp.isCrossApp("時計でタイマーのタブを開いて", apps)) // タイマー is a clock alias
        assertFalse(CrossApp.isCrossApp("設定でディスプレイを開いて、画面モードの項目を開いて", apps))
        assertFalse(CrossApp.isCrossApp("Chromeでexample.netを開いて、このページのタイトルを教えて", apps))
        assertFalse(CrossApp.isCrossApp("ユーチューブを開いて", apps)) // two apps share the label: one mention
        assertFalse(CrossApp.isCrossApp("Wi-Fiはオンになってる？", apps))
        assertFalse(CrossApp.isCrossApp("時計でアラームを7時に設定して", apps)) // 設定して is a verb
        assertFalse(CrossApp.isCrossApp("電卓で12かける3を計算して", apps))
    }
}
