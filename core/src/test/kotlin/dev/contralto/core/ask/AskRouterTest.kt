package dev.contralto.core.ask

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AskRouterTest {
    @Test fun onlyClearGeneralQuestionsAreScreenIndependent() {
        assertTrue(AskRouter.screenIndependent("うるう年は何日？"))
        assertTrue(AskRouter.screenIndependent("Why is the sky blue?"))
        assertFalse(AskRouter.screenIndependent("この画面には何が表示されていますか？"))
        assertFalse(AskRouter.screenIndependent("このページのタイトルを教えて"))
        assertFalse(AskRouter.screenIndependent("みなとタワーの高さを調べて教えて"))
        assertFalse(AskRouter.screenIndependent("メールで次の会議はいつ？"))
        assertFalse(AskRouter.screenIndependent("Wi-Fiをオンにして"))
        assertFalse(AskRouter.screenIndependent("How long was my run in Strava?", otherApps = true))
    }
}
