package dev.contralto.core.rules

import dev.contralto.core.AppEntry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class AppChoiceTest {
    private val apps = listOf(
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YouTube", "com.google.android.youtube.tv"),
        AppEntry("YouTube", "com.google.android.apps.youtube.kids"),
        AppEntry("設定", "com.android.settings"),
    )

    @Test fun tiedLaunchesAreAQuestion() {
        val q = assertNotNull(AppChoice.ambiguousLaunch("ユーチューブを開いて", apps))
        assertEquals(3, q.candidates.size)
        assertEquals(listOf("youtube", "tv", "kids"), q.hints)
        assertEquals("YouTube が 3 つあります。1つ目 youtube、2つ目 tv、3つ目 kids。どれにしますか？", AppChoice.question(q))
        assertNull(AppChoice.ambiguousLaunch("設定を開いて", apps))
        assertNull(AppChoice.ambiguousLaunch("Wi-Fiはオンになってる？", apps))
    }

    @Test fun answersByPositionWordOrStop() {
        val q = AppChoice.ambiguousLaunch("ユーチューブを開いて", apps)!!
        for ((t, i) in listOf("1つ目" to 0, "一つ目" to 0, "最初の" to 0, "2番" to 1, "２番目" to 1, "ふたつめ" to 1, "3" to 2,
            "最後" to 2, "kids" to 2, "キッズじゃなくてtvの方" to 1, "TV" to 1)) {
            assertEquals(AppChoice.Answer.Pick(i), AppChoice.parseAnswer(t, q), t)
        }
        assertIs<AppChoice.Answer.Cancel>(AppChoice.parseAnswer("やめて", q))
        assertIs<AppChoice.Answer.Cancel>(AppChoice.parseAnswer("キャンセル", q))
        assertIs<AppChoice.Answer.Unclear>(AppChoice.parseAnswer("うーん", q))
        assertIs<AppChoice.Answer.Unclear>(AppChoice.parseAnswer("5番", q))
    }

    @Test fun aUserAliasBreaksTheTie() {
        val chosen = apps.map { if (it.packageName.endsWith(".tv")) it.copy(aliases = listOf("ユーチューブ")) else it }
        val r = AppMatcher.match("ユーチューブ", chosen)
        assertIs<AppMatcher.Result.Match>(r)
        assertEquals("com.google.android.youtube.tv", r.app.packageName)
        assertNull(AppChoice.ambiguousLaunch("ユーチューブを開いて", chosen))
        // The label itself still ties for the others unless the alias is that label too.
        val byLabel = apps.map { if (it.packageName.endsWith(".kids")) it.copy(aliases = listOf("YouTube")) else it }
        assertEquals("com.google.android.apps.youtube.kids", (AppMatcher.match("YouTube", byLabel) as AppMatcher.Result.Match).app.packageName)
    }
}
