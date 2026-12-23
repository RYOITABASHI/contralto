package dev.contralto.core.safety

import dev.contralto.core.Action
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UserLimitsTest {
    @Test fun saidNotToSubmit() {
        for (c in listOf("Chromeのアドレス欄に入力して。確定はしないで", "検索欄に入れて、検索はしないで", "送信しないで下書きにして",
            "入力だけして保存はしないで", "type it but don't submit", "write it without sending")) {
            assertTrue(UserLimits.forbidsSubmit(c), c)
        }
        for (c in listOf("Chromeでexample.comを開いて", "猫を検索して", "設定の端末情報でモデル名を見て、Chromeのアドレス欄に入力して")) {
            assertFalse(UserLimits.forbidsSubmit(c), c)
        }
    }

    @Test fun enterIsDroppedOnlyWhenForbidden() {
        val t = Action.TypeText(1, "x", submit = true)
        assertEquals(Action.TypeText(1, "x"), UserLimits.apply(t, "入力して。確定はしないで"))
        assertEquals(t, UserLimits.apply(t, "入力して検索して"))
        assertEquals(Action.Back, UserLimits.apply(Action.Back, "確定はしないで"))
    }
}
