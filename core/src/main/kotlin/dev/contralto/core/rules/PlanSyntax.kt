package dev.contralto.core.rules

import dev.contralto.core.i18n.Lang

/** "<item> in <app>" / 「<app>で<item>を開いて」: a regex and which groups hold the app and the item. */
internal class InAppForm(val regex: Regex, val app: Int, val item: Int)

/** An arithmetic command split into the app named (or ""), the expression, and whether "calculate" was said. */
internal class ArithExpr(val named: String, val expr: String, val explicit: Boolean)

/** How one language says arithmetic: the operator words and how to find the expression in a command. */
internal class ArithSyntax(val ops: List<Pair<Regex, Char>>, val split: (String) -> ArithExpr?)

/** How one language joins several steps in one command, for [CommandPlanner]. */
internal class PlanSyntax(
    val clauseSplit: Regex,
    /** Removed from the start of each clause (「それから」, "then"). */
    val clauseLead: Regex,
    val inApp: List<InAppForm>,
    /** Removed from the end of an item label (「の項目」, " tab"). */
    val itemSuffix: Regex,
    /** Removed from the start of an item label ("the "); null for none. Non-null also unquotes the label. */
    val itemPrefix: Regex?,
    val questionish: Regex,
    /** Group 1 = the place a goal starts at. */
    val goalPlace: List<Regex>,
    /** A place holding one of these is a sentence, not a place. */
    val placeForbidden: String,
    /** Joins the clauses left to the brain. */
    val joiner: String,
    /** Applied before splitting ("in Settings, open Display" must stay one clause); null for none. */
    val preJoin: Pair<Regex, String>?,
    val arithmetic: ArithSyntax,
) {
    companion object {
        fun of(lang: Lang): PlanSyntax = when (lang) {
            Lang.JA -> JA
            Lang.EN -> EN
            Lang.ZH -> ZH
        }

        private val I = RegexOption.IGNORE_CASE
        private const val N = "(\\d+(?:\\.\\d+)?)"

        // ------------------------------------------------------------------ Japanese (reference)

        private val JA_ARITH = Regex("^(?:(.{1,12}?)(?:アプリ)?で)?(.+?)(?:を|は)?(計算して|計算|けいさんして)?$")
        /** 「17に10をかける」「5に3を足して」「10から4を引く」「100を4で割って」 → the operator form the tokenizer reads. */
        private val JA_PHRASES: List<Pair<Regex, String>> = listOf(
            Regex("^${N}に${N}を(?:かけ|掛け)(?:る|て|た)?$") to "$1かける$2",
            Regex("^${N}に${N}を(?:たし|足し|たす|足す|加え|くわえ)(?:て|る)?$") to "$1たす$2",
            Regex("^${N}から${N}を(?:ひ|引)(?:く|いて)$") to "$1ひく$2",
            Regex("^${N}を${N}で(?:わ|割)(?:る|って)$") to "$1わる$2",
        )

        private fun jaPhrase(expr: String): String =
            JA_PHRASES.firstOrNull { it.first.matches(expr) }?.let { (re, to) -> re.replace(expr, to) } ?: expr

        val JA = PlanSyntax(
            clauseSplit = Regex("[、。,]+|(?<=て)から(?=.)"),
            clauseLead = Regex("^(?:それから|そのあと|その後|そして|次に|で)[、,]?\\s*"),
            inApp = listOf(
                InAppForm(
                    Regex("^(.{1,20}?)(?:アプリ)?(?:で|の)(.{1,40}?)(?:を|の)?(?:開いて|ひらいて|開く|押して|おして|タップして|選んで|表示して|見せて)$"),
                    app = 1, item = 2,
                ),
            ),
            itemSuffix = Regex("(?:の)?(?:項目|タブ|ボタン|メニュー|ページ|画面|欄|アイコン)$"),
            itemPrefix = null,
            questionish = Regex("何|なに|どこ|どれ|どう|いくら|いくつ|教えて|\\?|か$"),
            goalPlace = listOf(Regex("^(.{1,20}?)(?:の(?:項目|タブ|ページ|画面))?(?:で|を開いて|を開き|に移動して)(.+)$")),
            placeForbidden = "、。,を{}",
            joiner = "、",
            preJoin = null,
            arithmetic = ArithSyntax(
                ops = listOf(
                    Regex("^(?:かける|掛ける|かけ|掛け|×|x|X|\\*)") to '*',
                    Regex("^(?:たす|足す|プラス|\\+)") to '+',
                    Regex("^(?:ひく|引く|マイナス|-|−|－)") to '-',
                    Regex("^(?:わる|割る|÷|/)") to '/',
                ),
                split = { c ->
                    JA_ARITH.matchEntire(c)?.let { m ->
                        ArithExpr(m.groupValues[1].trim(), jaPhrase(m.groupValues[2].replace(" ", "")), m.groupValues[3].isNotEmpty())
                    }
                },
            ),
        )

        // ------------------------------------------------------------------ English

        private const val EN_ITEM_VERB = "(?:open|go\\s+to|show|tap|click|select|press|find|choose)"
        private val EN_OPS = "times|multiplied\\s*by|x|×|\\*|plus|\\+|minus|less|-|−|－|divided\\s*by|over|÷|/"
        private val EN_EXPR = Regex("\\d+(?:\\.\\d+)?(?:\\s*(?:$EN_OPS)\\s*\\d+(?:\\.\\d+)?)+", I)
        private const val EN_CALC_VERB = "calculate|compute|work\\s+out|figure\\s+out|what\\s+is|what's|how\\s+much\\s+is"
        private val EN_ARITH_VERB_ONLY = Regex("^($EN_CALC_VERB)?$", I)
        /** "on the calculator", "use the calculator to calculate", "calculator:". */
        private val EN_ARITH_NAMED = Regex(
            "^(?:(?:in|on|with|using|use|open)\\s+)?(?:the\\s+)?(.{1,15}?)(?:\\s+app)?(?:(?:\\s*(?:,|and|to|:)\\s*|\\s+)($EN_CALC_VERB))?$",
            I,
        )
        private val EN_ARITH_SUFFIX = Regex("^(?:(?:in|on|with|using)\\s+(?:the\\s+)?(.{1,15}?)(?:\\s+app)?)?$", I)
        private val EN_EXPLICIT = Regex("^(?:calculate|compute|work\\s+out|figure\\s+out)$", I)
        /** "multiply 17 by 10", "add 5 and 3", "subtract 4 from 10", "divide 100 by 4" → operator form. */
        private val EN_PHRASES: List<Pair<Regex, String>> = listOf(
            Regex("\\bmultiply\\s+$N\\s+(?:by|and|with)\\s+$N", I) to "$1 times $2",
            Regex("\\badd\\s+$N\\s+(?:and|to|plus)\\s+$N", I) to "$1 plus $2",
            Regex("\\bsubtract\\s+$N\\s+from\\s+$N", I) to "$2 minus $1",
            Regex("\\bdivide\\s+$N\\s+by\\s+$N", I) to "$1 divided by $2",
        )

        private fun enSplit(c: String): ArithExpr? {
            val s = EN_PHRASES.fold(c) { acc, (re, to) -> acc.replace(re, to) }
            val m = EN_EXPR.find(s) ?: return null
            val p = s.substring(0, m.range.first).trim().trimEnd(',', ':').trim()
            // Before the expression: only a verb ("calculate"), or the app (and maybe a verb).
            val (preNamed, verb) = EN_ARITH_VERB_ONLY.matchEntire(p)?.let { "" to it.groupValues[1] }
                ?: EN_ARITH_NAMED.matchEntire(p)?.let { it.groupValues[1].trim() to it.groupValues[2] }
                ?: return null
            // After it: nothing, or "on the calculator".
            val post = EN_ARITH_SUFFIX.matchEntire(s.substring(m.range.last + 1).trim()) ?: return null
            return ArithExpr(preNamed.ifEmpty { post.groupValues[1].trim() }, m.value, EN_EXPLICIT.matches(verb))
        }

        val EN = PlanSyntax(
            clauseSplit = Regex(
                "\\s*[;.]\\s+|\\s*,\\s*(?:and\\s+)?then\\s+|\\s+and\\s+then\\s+|\\s+then\\s+|\\s*,?\\s+after\\s+that\\s*,?\\s*" +
                    "|\\s*,\\s*(?:and\\s+)?(?=${EnIntents.VERB}\\b)|\\s+and\\s+(?=${EnIntents.VERB}\\b)",
                I,
            ),
            clauseLead = Regex("^(?:(?:and\\s+)?(?:then|next|after\\s+that|afterwards|also|finally)\\b|and\\b)\\s*,?\\s*", I),
            inApp = listOf(
                // "open Display in Settings"
                InAppForm(Regex("^$EN_ITEM_VERB\\s+(?:the\\s+)?(.{1,40}?)\\s+(?:in|on|inside|within|from)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?$", I), app = 2, item = 1),
                // "in Settings open Display" (the comma is removed by preJoin)
                InAppForm(Regex("^(?:in|on|inside)\\s+(?:the\\s+)?(.{1,20}?)(?:\\s+app)?\\s+$EN_ITEM_VERB\\s+(?:the\\s+)?(.{1,40}?)$", I), app = 1, item = 2),
            ),
            itemSuffix = Regex("\\s+(?:item|tab|button|menu|page|screen|option|section|icon)$", I),
            itemPrefix = Regex("^the\\s+", I),
            questionish = Regex("\\?|\\b(?:what|where|which|how|who|when|why|tell)\\b", I),
            goalPlace = listOf(
                Regex("^(?:in|on|under)\\s+(?:the\\s+)?(.{1,24}?)(?:\\s+(?:tab|page|screen|section|menu))?\\s*,\\s*(.+)$", I),
                Regex("^(?:open|go\\s+to|tap)\\s+(?:the\\s+)?(.{1,24}?)(?:\\s+(?:tab|page|screen|section|menu))?\\s*,?\\s+and\\s+(.+)$", I),
            ),
            placeForbidden = ",{}",
            joiner = ", ",
            preJoin = Regex("^((?:in|on|inside)\\s+(?:the\\s+)?[^,]{1,20}?)\\s*,\\s*", I) to "$1 ",
            arithmetic = ArithSyntax(
                ops = listOf(
                    Regex("^(?:times|multipliedby|x|×|\\*)", I) to '*',
                    Regex("^(?:plus|\\+)", I) to '+',
                    Regex("^(?:minus|less|-|−|－)", I) to '-',
                    Regex("^(?:dividedby|over|÷|/)", I) to '/',
                ),
                split = ::enSplit,
            ),
        )

        // ------------------------------------------------------------------ Simplified Chinese

        private const val ZH_ITEM_VERB = "(?:打开|点击|点按|点开|点|按|选择|进入|查看|找到)"
        private const val ZH_IN = "(?:里面|里|中|上)"
        private val ZH_OPS = "乘以|乘|×|x|\\*|加上|加|\\+|减去|减|-|−|－|除以|÷|/"
        private val ZH_EXPR = Regex("\\d+(?:\\.\\d+)?(?:\\s*(?:$ZH_OPS)\\s*\\d+(?:\\.\\d+)?)+", I)
        private const val ZH_CALC_VERB = "计算一下|计算|算一下|算算|算"
        /** Before the expression: 「用计算器算」「在计算器里」「计算」, or nothing. */
        private val ZH_ARITH_PREFIX = Regex("^(?:(?:用|在|打开)\\s*(.{1,12}?)(?:应用)?$ZH_IN?\\s*[，,:：]?\\s*)?($ZH_CALC_VERB)?$", I)
        /** After it: 「等于多少」「是多少」, maybe 「用计算器算」. */
        private val ZH_ARITH_SUFFIX = Regex(
            "^(?:等于多少|是多少|得多少|等于几|等于|得几)?\\s*[，,]?\\s*(?:(?:用|在)\\s*(.{1,12}?)(?:应用)?$ZH_IN?\\s*(?:$ZH_CALC_VERB)?)?[?？]?$",
            I,
        )

        private fun zhSplit(c: String): ArithExpr? {
            val m = ZH_EXPR.find(c) ?: return null
            val pre = ZH_ARITH_PREFIX.matchEntire(c.substring(0, m.range.first).trim()) ?: return null
            val post = ZH_ARITH_SUFFIX.matchEntire(c.substring(m.range.last + 1).trim()) ?: return null
            val named = pre.groupValues[1].trim().ifEmpty { post.groupValues[1].trim() }
            return ArithExpr(named, m.value, pre.groupValues[2].isNotEmpty())
        }

        val ZH = PlanSyntax(
            clauseSplit = Regex("\\s*[，,；;。]+\\s*|\\s*(?:然后再|然后|接着|之后|随后)\\s*|(?<=\\S)\\s*(?:并且|再)(?=${ZhIntents.VERB})"),
            clauseLead = Regex("^(?:然后再|然后|接着|之后|随后|并且|并|再|最后|还有|另外)[，,]?\\s*"),
            inApp = listOf(
                // 「在设置里打开显示」 (the comma of 「在设置里，打开显示」 is removed by preJoin)
                InAppForm(Regex("^在\\s*(.{1,20}?)(?:应用)?$ZH_IN\\s*$ZH_ITEM_VERB\\s*(.{1,40}?)$", I), app = 1, item = 2),
                // 「打开设置里的显示」「打开设置的显示」
                InAppForm(Regex("^$ZH_ITEM_VERB\\s*(.{1,20}?)(?:应用)?(?:里面的|里的|中的|的)(.{1,40}?)$", I), app = 1, item = 2),
            ),
            itemSuffix = Regex("(?:选项|标签页|标签|按钮|菜单|页面|界面|栏目|图标|项)$"),
            itemPrefix = Regex("^(?:那个|这个)"),
            questionish = Regex("[?？]|什么|哪|怎么|如何|多少|几|吗|呢|告诉"),
            goalPlace = listOf(
                Regex("^在\\s*(.{1,24}?)(?:的?(?:标签页|标签|页面|界面|选项))?$ZH_IN\\s*[，,]?\\s*(.+)$"),
                Regex("^(?:打开|进入)\\s*(.{1,24}?)(?:的?(?:标签页|标签|页面|界面|选项))?\\s*[，,]\\s*(?:然后|再)?\\s*(.+)$"),
            ),
            placeForbidden = "，,{}",
            joiner = "，",
            preJoin = Regex("^(在\\s*[^，,]{1,20}?$ZH_IN)\\s*[，,]\\s*") to "$1",
            arithmetic = ArithSyntax(
                ops = listOf(
                    Regex("^(?:乘以|乘|×|x|X|\\*)") to '*',
                    Regex("^(?:加上|加|\\+)") to '+',
                    Regex("^(?:减去|减|-|−|－)") to '-',
                    Regex("^(?:除以|÷|/)") to '/',
                ),
                split = ::zhSplit,
            ),
        )
    }
}
