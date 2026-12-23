package dev.contralto.core.rules

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ChoiceForgetTest {
    @Test fun parsesForgetPhrasings() {
        assertEquals("カレンダー", ChoiceForget.parse("カレンダーの選択を忘れて"))
        assertEquals("カレンダー", ChoiceForget.parse("カレンダー の選択を忘れてください。"))
        assertEquals("カレンダー", ChoiceForget.parse("カレンダーはどっちか聞き直して"))
        assertEquals("カレンダー", ChoiceForget.parse("カレンダーはどのアプリか、また聞いて"))
        assertNull(ChoiceForget.parse("カレンダーを開いて"))
        assertNull(ChoiceForget.parse("予定を忘れないように"))
    }

    @Test fun forgetsTheWordAndItsGroupOnly() {
        val saved = setOf("カレンダー", "calendar", "カメラ")
        assertEquals(setOf("カレンダー", "calendar"), ChoiceForget.keys(saved, "カレンダー"))
        assertEquals(emptySet(), ChoiceForget.keys(setOf("カメラ"), "カレンダー"))
    }
}
