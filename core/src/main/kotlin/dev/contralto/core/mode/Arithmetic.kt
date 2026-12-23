package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.ModeMessages
import dev.contralto.core.rules.phrases.ArithPhrases
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/**
 * Spoken arithmetic answered at tier 0 (「12かける3は？」「3.5足す1.2はいくつ」): numbers with + - × ÷, × ÷ before
 * + -. Non-terminating division → 2 decimals (「約」); division by zero is said, not guessed. Commands that name the
 * calculator stay on the Calculator path.
 */
object Arithmetic {
    sealed interface Result {
        data class Value(val text: String, val approx: Boolean) : Result
        data object DivByZero : Result
    }

    /** [lang]: the command's language (its phrase table [ArithPhrases], the answer's [ModeMessages]). */
    fun answer(command: String, lang: Lang = Lang.JA): String? {
        val m = ModeMessages.of(lang)
        return when (val r = evaluate(command, lang)) {
            null -> null
            Result.DivByZero -> m.divByZero
            is Result.Value -> m.arithResult(r.text.let { if (it.startsWith("-")) m.negative(it.drop(1)) else it }, r.approx)
        }
    }

    fun evaluate(command: String, lang: Lang = Lang.JA): Result? {
        val t = ArithPhrases.of(lang)
        if (t.app.containsMatchIn(command)) return null
        var s = t.prepare(normalize(command))
        t.lead?.let { s = s.replace(it, "") }
        s = s.replace(t.tail, "")
        val tokens = tokenize(s, t.ops) ?: return null
        if (tokens.size < 3 || tokens.size % 2 == 0) return null
        val nums = ArrayList<BigDecimal>(); val ops = ArrayList<Char>()
        tokens.forEachIndexed { i, t -> if (i % 2 == 0) nums += (t as? BigDecimal ?: return null) else ops += (t as? Char ?: return null) }
        var approx = false
        // × ÷ first.
        val n2 = arrayListOf(nums[0]); val o2 = ArrayList<Char>()
        for (i in ops.indices) {
            val b = nums[i + 1]
            when (ops[i]) {
                '*' -> n2[n2.lastIndex] = n2.last().multiply(b)
                '/' -> {
                    if (b.signum() == 0) return Result.DivByZero
                    n2[n2.lastIndex] = try { n2.last().divide(b) } catch (e: ArithmeticException) {
                        approx = true; n2.last().divide(b, MathContext.DECIMAL64)
                    }
                }
                else -> { o2 += ops[i]; n2 += b }
            }
        }
        var v = n2[0]
        for (i in o2.indices) v = if (o2[i] == '+') v.add(n2[i + 1]) else v.subtract(n2[i + 1])
        if (approx) v = v.setScale(2, RoundingMode.HALF_UP)
        return Result.Value(plain(v), approx)
    }

    private fun plain(v: BigDecimal): String {
        val s = v.stripTrailingZeros()
        return (if (s.scale() < 0) s.setScale(0) else s).toPlainString()
    }

    private fun normalize(c: String): String = buildString {
        for (ch in c) when (ch) {
            in '０'..'９' -> append('0' + (ch - '０'))
            '．' -> append('.')
            ' ', '　', ',', '，' -> {}
            else -> append(ch)
        }
    }

    private val NUM = Regex("""^\d+(?:\.\d+)?""")

    /** Alternating number / operator tokens, or null when anything else is in the text. */
    private fun tokenize(s: String, ops: List<Pair<String, Char>>): List<Any>? {
        val out = ArrayList<Any>()
        var i = 0
        while (i < s.length) {
            val expectNum = out.size % 2 == 0
            if (expectNum) {
                // A leading minus on the first number (「マイナス3足す5」).
                var neg = false
                if (out.isEmpty()) ops.firstOrNull { (w, op) -> op == '-' && s.startsWith(w, i) }?.let { (w, _) ->
                    if (NUM.find(s.substring(i + w.length)) != null) { neg = true; i += w.length }
                }
                val m = NUM.find(s.substring(i)) ?: return null
                out += BigDecimal(m.value).let { if (neg) it.negate() else it }
                i += m.value.length
            } else {
                val (w, op) = ops.firstOrNull { (w, _) -> s.startsWith(w, i) } ?: return null
                out += op; i += w.length
            }
        }
        return out
    }
}
