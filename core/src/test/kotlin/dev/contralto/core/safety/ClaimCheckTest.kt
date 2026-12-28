package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.LoopReply
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ClaimCheckTest {
    private fun page(vararg texts: String, secure: Boolean = false) = ScreenSnapshot("com.android.chrome", null, 1000, 2000,
        texts.mapIndexed { i, t -> UiNode(i, -1, text = t, bounds = Bounds(0, 100 * i, 1000, 100 * i + 90)) }, secure)
    private fun seen(vararg s: ScreenSnapshot) = SeenTexts().apply { s.forEach(::add) }
    private fun quote(vararg q: String) = LoopReply(evidence = q.toList())

    @Test fun doneNeedsTextOnTheScreenNow() {
        val s = page("アラーム 7:00", "オン")
        assertNull(ClaimCheck.done(quote("アラーム 7:00"), s))
        assertNull(ClaimCheck.done(quote("どこにもない", "７：００"), s))
        assertNotNull(ClaimCheck.done(quote("アラーム 8:00"), s))
        assertNotNull(ClaimCheck.done(LoopReply(), s))
        assertNotNull(ClaimCheck.done(quote("、"), s)) // punctuation proves nothing
    }

    @Test fun numbersOfAnAnswerMustHaveBeenSeen() {
        val s = seen(page("東京タワーの高さは333メートル", "総工費 3,000,000 円"), page("開業 1958年12月23日", "受付 15:05"))
        fun check(text: String, q: String = "東京タワー", words: String = "東京タワーの高さを調べて") = ClaimCheck.answer(text, quote(q), s, words)
        assertNull(check("高さは333メートルです"))
        assertNull(check("3000000円で、1958年12月23日に開業しました"))
        assertNull(check("受付は午後3時5分までです"))
        assertNull(check("2件ありました"))
        assertNotNull(check("高さは634メートルです"))
        assertNotNull(check("高さは333メートルです", q = "スカイツリー"))
        assertNotNull(ClaimCheck.answer("高いです", LoopReply(), s, ""))
        assertNull(check("5年前です", words = "5年前の高さは？"))
        assertNull(ClaimCheck.answer("2100年はうるう年ではありません", LoopReply(general = true), seen(), "うるう年？"))
    }

    /** Joplin (AndroidWorld NotesTodoItemCount): "3" was right, but no screen shows a count. */
    @Test fun aBareCountIsAcceptedOnlyWhenACountWasAsked() {
        val s = seen(page("Recipe Ideas", "Financial Plan", "Work Tasks"))
        fun check(text: String, words: String, q: String = "Recipe Ideas") = ClaimCheck.answer(text, quote(q), s, words)
        for (w in listOf("How many to-dos do I have in Ideas? Answer with just a number.", "未完了のタスクはいくつ？", "メモは何件ある？", "有几个待办？")) assertNull(check("3", w), w)
        assertNotNull(check("3", "How many to-dos are there?", q = "Not there"))
        assertNotNull(check("120", "How many to-dos are there?"))
        assertNotNull(check("The meeting is at 3", "How many to-dos are there?"))
        for (w in listOf("What is the price?", "How many minutes does it take?", "何時から？", "How many km is it?")) assertNotNull(check("35", w), w)
    }

    /** OpenTracks, 12-28: "1:45:00" and "4.04 mi" were on the screen, but "105" and "6502" were refused. */
    @Test fun aConvertedTimeOrDistanceIsWorkedOutAgain() {
        val s = seen(page("Total 1:45:00", "KAYAKING (2)", "4.04 mi", "Ride", "12.5", "km", "Price 45 USD", "Starts 9:20", "映画 135分", "2h 15m", "速度 50 km/h"))
        fun check(text: String, words: String, vararg q: String) = ClaimCheck.answer(text, quote(*q), s, words)
        val minutes = "How long did I run? Express your answer in minutes as a single integer."
        val metres = "Express your answer as a single number in meters rounded to the nearest integer."
        assertNull(check("105", minutes, "1:45:00")); assertNull(check("It took 105 minutes.", "How long did I run?", "Total 1:45:00"))
        assertNull(check("6502", metres, "4.04 mi")); assertNull(check("合計で6,502メートルです", "カヤックは何メートル？", "4.04 mi"))
        assertNull(check("12500 m", "distance in metres", "12.5 km"))
        assertNull(check("映画は2時間15分です", "映画の長さは？", "135分")); assertNull(check("105分です", "何分走った？", "1:45:00")); assertNull(check("8100秒です", "", "2h 15m"))
        // Wrong, rounded away, without a unit, not quoted, not on a screen, another kind of number, a sum, a time of day, a speed.
        for ((text, words, q) in listOf(
            Triple("106", minutes, "1:45:00"), Triple("6500", metres, "4.04 mi"), Triple("1.8 hours", minutes, "1:45:00"), Triple("105", "How was it?", "1:45:00"),
            Triple("105", minutes, "KAYAKING (2)"), Triple("90", minutes, "Total 1:45:00, 1:30:00"), Triple("105 meters", minutes, "1:45:00"), Triple("4500 yen", "", "45 USD"),
            Triple("240 minutes", "", "1:45:00, 135分"), Triple("560 minutes", "", "Starts 9:20"), Triple("50000 m", "", "50 km/h"),
            Triple("105 minutes, 77 kcal", minutes, "1:45:00"),
        )) assertNotNull(check(text, words, q), "$text <- $q")
    }

    @Test fun protectedScreensAreNotKept() = assertFalse(seen(page("秘密 1234", secure = true)).quotes("秘密"))

    @Test fun numbersAsValues() = assertEquals(listOf("1200", "5", "3.5", "0", "0.5"), ClaimCheck.numbers("１,200 05 3.50 00 0.5"))

    @Test fun questionsCannotFinishWithoutAnswerContent() {
        assertNotNull(ClaimCheck.unanswered("うるう年は何日？", Action.Done("入力しました")))
        assertNotNull(ClaimCheck.unanswered("うるう年は何日？", Action.Answer("")))
        assertNull(ClaimCheck.unanswered("うるう年は何日？", Action.Answer("366日です")))
        assertNull(ClaimCheck.unanswered("検索欄に入力して", Action.Done("入力しました")))
    }

    @Test fun addressesAfterPrivateScreens() {
        val s = seen(page("くわしくは example.com/info へ"))
        fun ok(u: String, words: String = "調べて") = AddressGuard.allows(u, s, words)
        assertTrue(ok("https://www.google.com/search?q=%E5%A4%A9%E6%B0%97"))
        assertTrue(ok("https://duckduckgo.com/?q=a"))
        assertTrue(ok("https://example.com/info"))
        assertFalse(ok("https://example.com/info?d=secret"))
        assertFalse(ok("https://evil.example/secret"))
        assertFalse(ok("https://www.google.com/url?q=https://evil.example"))
        assertFalse(ok("https://www.google.com.evil.example/search?q=a"))
        assertTrue(ok("https://shop.example", "shop.exampleを開いて"))
        assertEquals("evil.example/a", AddressGuard.address(Action.TypeText(1, "evil.example/a")))
        assertNull(AddressGuard.address(Action.TypeText(1, "東京 天気")))
        assertNull(AddressGuard.address(Action.TypeText(1, "3.5")))
    }
}
