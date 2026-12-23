package dev.contralto.core.rules

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.i18n.Lang
import java.math.BigDecimal
import java.math.MathContext
import java.math.RoundingMode

/** One step of a [CommandPlan]. */
sealed interface PlanStep {
    /** A fixed action that needs no screen (launch an app). */
    data class Act(val action: Action) : PlanStep

    /**
     * A tier-0 sub-command for whatever screen is current when the step runs (labels are re-resolved on the new
     * screen; node ids are never carried across a screen change). [optional]: skip it when nothing matches.
     */
    data class Rule(val command: String, val optional: Boolean = false) : PlanStep

    /** The rest of the command, for the brain (e.g. a question about the page the steps before opened). */
    data class Brain(val command: String) : PlanStep

    /** Say what the calculator shows. [expected] is Contralto's own result of the expression, to catch a mis-tapped key. */
    data class ReadCalculator(val expected: String?) : PlanStep
}

data class CommandPlan(val steps: List<PlanStep>, val explanation: String) {
    /** True when the brain is never needed. */
    val ruleOnly: Boolean get() = steps.none { it is PlanStep.Brain }
}

/**
 * Tier 0 for multi-step commands, no model: splits a command into steps that each need only the screen at the
 * time they run.
 *
 *  - 「電卓で12かける3を計算して」 → launch the calculator, clear, key taps (spoken operators through [ScreenAliases]),
 *    =, then read the display.
 *  - 「<app>で<item>を開いて」 → launch the app, then tap the item (scroll-and-retry applies).
 *  - Clauses joined by 、 / てから: each clause that tier 0 understands becomes a step; the first one it does not
 *    understand (a question, a toggle, …) and everything after it go to the brain as one step.
 *
 * Returns null when there is nothing to split (a single plain command, or a first clause only the brain can do):
 * the normal path handles those.
 */
object CommandPlanner {
    /**
     * The place a goal starts at, for a tier-0 tap before the brain: 「端末情報でモデル名を確認する」 → 端末情報,
     * "in About phone, read the model name" → About phone.
     * Null when the goal does not start with a place or the place is a whole sentence.
     */
    fun goalPlace(goal: String, lang: Lang = Lang.JA): String? {
        val syn = PlanSyntax.of(lang)
        val g = CommandText.nfkc(goal).trim()
        val m = syn.goalPlace.firstNotNullOfOrNull { it.matchEntire(g) } ?: return null
        val place = m.groupValues[1].trim()
        if (place.isEmpty() || place.any { it in syn.placeForbidden }) return null
        return place
    }

    /** "<app>で" / "in <app>, ": put before a goal so [plan] knows which app it is for. */
    fun inAppPrefix(app: String, lang: Lang): String = when (lang) {
        Lang.JA -> "${app}で"
        Lang.EN -> "in $app, "
        Lang.ZH -> "在${app}里"
    }

    fun plan(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): CommandPlan? {
        val syn = PlanSyntax.of(lang)
        val c = CommandText.clean(command, lang)
        if (c.isEmpty()) return null
        arithmetic(c, apps, lang)?.let { return it }

        val joined = syn.preJoin?.let { (re, to) -> c.replace(re, to) } ?: c
        val clauses = joined.split(syn.clauseSplit).map { it.trim().replace(syn.clauseLead, "").trim() }.filter { it.isNotEmpty() }
        if (clauses.isEmpty()) return null
        val steps = ArrayList<PlanStep>()
        for ((i, clause) in clauses.withIndex()) {
            val mapped = clauseSteps(clause, first = i == 0, apps, lang, syn)
            if (mapped == null) {
                if (i == 0) return null // only the brain can start this one
                steps += PlanStep.Brain(clauses.drop(i).joinToString(syn.joiner))
                break
            }
            steps += mapped
        }
        if (steps.size < 2) return null
        return CommandPlan(steps, "plan: ${steps.size} steps from ${clauses.size} clause(s)")
    }

    /** Tier-0 steps for one clause, or null when tier 0 cannot do it. */
    private fun clauseSteps(clause: String, first: Boolean, apps: List<AppEntry>, lang: Lang, syn: PlanSyntax): List<PlanStep>? {
        val intent = IntentParser.parse(clause, lang)
        if (intent is Intent.OpenUrl) return listOf(PlanStep.Rule(clause))
        for (form in syn.inApp) {
            val m = form.regex.matchEntire(clause) ?: continue
            val app = AppMatcher.match(m.groupValues[form.app], apps)
            val item = itemLabel(m.groupValues[form.item], syn)
            if (app is AppMatcher.Result.Match && item != null) {
                return listOf(PlanStep.Act(Action.LaunchApp(app.app.packageName)), tapStep(item))
            }
        }
        return when (intent) {
            is Intent.Back, is Intent.Home, is Intent.Scroll, is Intent.Type, is Intent.Launch -> listOf(PlanStep.Rule(clause))
            // First clause: launch-or-tap as usual. Later clauses act on the screen the earlier ones opened, so
            // "タイマーを開いて" there means the on-screen タイマー tab, not the clock app (タイマー is one of its names).
            is Intent.Open -> if (first) listOf(PlanStep.Rule(clause)) else itemLabel(intent.target, syn)?.let { listOf(tapStep(it)) }
            is Intent.Tap -> if (first) listOf(PlanStep.Rule(clause)) else itemLabel(intent.target, syn)?.let { listOf(tapStep(it)) }
            else -> null
        }
    }

    /** Contralto's own sub-command for a tap; always the Japanese form (it is internal, quoted, and parses in any language). */
    private fun tapStep(label: String) = PlanStep.Rule("「$label」を押して")

    private fun itemLabel(raw: String, syn: PlanSyntax): String? {
        var t = raw.trim().removeSurrounding("「", "」").trim()
        syn.itemPrefix?.let { t = unquote(t.replace(it, "").trim()).ifEmpty { t } }
        val stripped = t.replace(syn.itemSuffix, "").trim().ifEmpty { t }
        if (stripped.isEmpty() || stripped.length > 30 || syn.questionish.containsMatchIn(stripped)) return null
        return stripped
    }

    // ------------------------------------------------------------------ arithmetic

    private val NUMBER = Regex("\\d+(?:\\.\\d+)?")
    /** Spoken name of each operator key; [ScreenAliases] maps it to the key's label on any calculator. */
    private val KEY_NAME = mapOf('*' to "かける", '+' to "たす", '-' to "ひく", '/' to "わる")
    private val CALCULATOR_NAMES = listOf("電卓", "計算機", "calculator", "计算器")

    /**
     * 「電卓で12かける3を計算して」 / 「12たす5を計算して」 / "calculate 12 times 3 on the calculator". Needs the calculator
     * named, or an explicit "calculate", and at least one operator. Digits only (speech recognition writes numbers as
     * digits). The key taps are Contralto's own Japanese sub-commands whatever the language ([ScreenAliases] maps them to
     * the keys of any calculator).
     */
    fun arithmetic(c: String, apps: List<AppEntry>, lang: Lang = Lang.JA): CommandPlan? {
        val syn = PlanSyntax.of(lang).arithmetic
        val e = syn.split(c) ?: return null
        val named = e.named
        if (named.isEmpty() && !e.explicit) return null
        val calc = calculatorApp(apps) ?: return null
        if (named.isNotEmpty()) {
            val r = AppMatcher.match(named, apps)
            if (r !is AppMatcher.Result.Match || r.app.packageName != calc.packageName) return null
        }
        val tokens = tokenize(e.expr.replace(" ", ""), syn.ops) ?: return null
        if (tokens.size < 3) return null
        val steps = ArrayList<PlanStep>()
        steps += PlanStep.Act(Action.LaunchApp(calc.packageName))
        steps += PlanStep.Rule("「クリア」を押して", optional = true)
        for (t in tokens) {
            if (t is Char) steps += PlanStep.Rule("「${KEY_NAME.getValue(t)}」を押して")
            else for (ch in t as String) steps += PlanStep.Rule("「$ch」を押して")
        }
        steps += PlanStep.Rule("「イコール」を押して")
        steps += PlanStep.ReadCalculator(evaluate(tokens))
        return CommandPlan(steps, "arithmetic: ${tokens.size} tokens on ${calc.packageName}")
    }

    private fun calculatorApp(apps: List<AppEntry>): AppEntry? =
        CALCULATOR_NAMES.firstNotNullOfOrNull { (AppMatcher.match(it, apps) as? AppMatcher.Result.Match)?.app }

    /** number (op number)+ → alternating String / Char tokens, or null. */
    private fun tokenize(expr: String, ops: List<Pair<Regex, Char>>): List<Any>? {
        val out = ArrayList<Any>()
        var rest = expr
        var wantNumber = true
        while (rest.isNotEmpty()) {
            if (wantNumber) {
                val n = NUMBER.find(rest)?.takeIf { it.range.first == 0 } ?: return null
                out += n.value
                rest = rest.substring(n.value.length)
            } else {
                val (len, op) = ops.firstNotNullOfOrNull { (re, op) -> re.find(rest)?.let { it.value.length to op } } ?: return null
                out += op
                rest = rest.substring(len)
            }
            wantNumber = !wantNumber
        }
        return if (wantNumber) null else out // must end with a number
    }

    /** Standard precedence (× ÷ before + −), as the calculator applies it. Null on division by zero. */
    internal fun evaluate(tokens: List<Any>): String? {
        val mc = MathContext(16, RoundingMode.HALF_EVEN)
        val terms = ArrayList<BigDecimal>()
        val signs = ArrayList<Char>()
        var cur = BigDecimal(tokens[0] as String)
        var i = 1
        while (i < tokens.size) {
            val op = tokens[i] as Char
            val v = BigDecimal(tokens[i + 1] as String)
            when (op) {
                '*' -> cur = cur.multiply(v, mc)
                '/' -> { if (v.signum() == 0) return null; cur = cur.divide(v, mc) }
                else -> { terms += cur; signs += op; cur = v }
            }
            i += 2
        }
        var acc = terms.firstOrNull() ?: cur
        if (terms.isNotEmpty()) {
            for (k in 1 until terms.size) acc = if (signs[k - 1] == '+') acc.add(terms[k]) else acc.subtract(terms[k])
            acc = if (signs.last() == '+') acc.add(cur) else acc.subtract(cur)
        }
        return acc.stripTrailingZeros().toPlainString()
    }
}

/** Reads the result a calculator shows (its formula / result field), digits only. */
object CalculatorDisplay {
    private val FIELD = Regex("(?:formula|result|display)", RegexOption.IGNORE_CASE)
    private val NUM = Regex("-?[0-9][0-9,]*(?:\\.[0-9]+)?")

    /** The last number on the calculator's result / formula field, without separators; null when there is none. */
    fun read(screen: ScreenSnapshot): String? {
        val fields = screen.nodes.filter { n ->
            n.visibleToUser && (n.resourceId?.substringAfterLast('/')?.let { FIELD.containsMatchIn(it) } == true || n.editable)
        }
        // A separate result view (shown after =) wins over the formula field.
        val ordered = fields.sortedByDescending { it.resourceId?.contains("result", ignoreCase = true) == true }
        for (n in ordered) {
            val t = CommandText.nfkc(n.text ?: continue).replace('−', '-').replace('－', '-')
            val last = NUM.findAll(t).lastOrNull()?.value ?: continue
            return last.replace(",", "")
        }
        return null
    }

    /** Same number (36 == 36.0). */
    fun same(a: String?, b: String?): Boolean {
        if (a == null || b == null) return false
        val x = a.toBigDecimalOrNull() ?: return false
        val y = b.toBigDecimalOrNull() ?: return false
        return x.compareTo(y) == 0
    }
}
