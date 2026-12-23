package dev.contralto.core.mode

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ArithmeticTest {
    @Test fun spokenQuestions() {
        assertEquals("36です", Arithmetic.answer("12かける3は？"))
        assertEquals("4.7です", Arithmetic.answer("3.5足す1.2はいくつ"))
        assertEquals("14です", Arithmetic.answer("2たす3かける4は？"))          // × before +
        assertEquals("マイナス2です", Arithmetic.answer("3引く5は"))
        assertEquals("約3.33です", Arithmetic.answer("10割る3は？"))
        assertEquals("2.5です", Arithmetic.answer("10÷4"))
        assertEquals("0では割れません", Arithmetic.answer("5割る0は？"))
        assertEquals("36です", Arithmetic.answer("１２×３は何？"))
        assertEquals("2です", Arithmetic.answer("マイナス3足す5は？"))
    }

    @Test fun notArithmetic() {
        assertNull(Arithmetic.answer("電卓で12かける3を計算して"))  // the Calculator path
        assertNull(Arithmetic.answer("12時に起こして"))
        assertNull(Arithmetic.answer("Wi-Fiの状態は？"))
        assertNull(Arithmetic.answer("3は？"))
    }
}
