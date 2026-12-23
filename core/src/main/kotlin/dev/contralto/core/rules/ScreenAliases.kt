package dev.contralto.core.rules

/**
 * Spoken names for on-screen controls whose label is a symbol or a digit (calculator keys, dial pads).
 *
 * On the Fold6 the Samsung Calculator "+" key has text "+" and description "足し算"; nobody says either,
 * they say プラス / たす (P0 failure mode 4). Each spoken form maps to the label candidates to try, in order;
 * both text and contentDescription are matched by [NodeMatcher]. Keys are [matchKey] forms.
 * Used only after the literal target found nothing, so a real on-screen "は" or "に" still wins.
 * Spoken forms are Japanese, English and Chinese; the same table serves every language (keys do not collide).
 */
object ScreenAliases {
    // Label candidates in order: the symbol first (the same on every calculator), then the descriptions a
    // Japanese, English or Chinese calculator gives the key.
    private val PLUS = listOf("+", "足し算", "プラス", "Plus", "Add", "加")
    private val MINUS = listOf("−", "-", "引き算", "マイナス", "Minus", "Subtract", "减")
    private val TIMES = listOf("×", "*", "掛け算", "かける", "Multiplication", "Multiply", "乘")
    private val DIVIDE = listOf("÷", "/", "割り算", "わる", "Division", "Divide", "除")
    private val EQUALS = listOf("=", "計算", "イコール", "Equal", "Equals", "等于")
    private val CLEAR = listOf("C", "AC", "クリア", "Clear", "清除")
    private val POINT = listOf(".", "小数点", "Decimal point", "Point")
    private val BACKSPACE = listOf("バックスペース", "削除", "⌫", "Backspace", "退格")
    /** Settings rows named differently per locale: Chinese Android says WLAN for Wi-Fi. */
    private val WIFI = listOf("Wi-Fi", "WLAN", "无线局域网")
    private val BLUETOOTH = listOf("Bluetooth", "蓝牙")

    private val TABLE: Map<String, List<String>> = buildMap {
        fun put(spoken: List<String>, labels: List<String>) = spoken.forEach { put(matchKey(it), labels) }
        put(listOf("プラス", "たす", "足す", "たし算", "足し算", "ぷらす"), PLUS)
        put(listOf("マイナス", "ひく", "引く", "ひき算", "引き算"), MINUS)
        put(listOf("かける", "掛ける", "かけ算", "掛け算", "×", "x", "ばつ", "バツ"), TIMES)
        put(listOf("わる", "割る", "わり算", "割り算", "÷"), DIVIDE)
        put(listOf("イコール", "いこーる", "は", "答え", "こたえ", "計算", "けいさん"), EQUALS)
        put(listOf("クリア", "くりあ", "オールクリア"), CLEAR)
        put(listOf("てん", "点", "小数点", "しょうすうてん", "ドット"), POINT)
        put(listOf("バックスペース", "一文字消して", "いちもじけして"), BACKSPACE)
        // English (spoken words only; "delete" is not one: it would find a 削除 / Delete button).
        put(listOf("plus", "add"), PLUS)
        put(listOf("minus", "subtract"), MINUS)
        put(listOf("times", "multiply", "multiplied by", "multiplication"), TIMES)
        put(listOf("divide", "divided by", "division"), DIVIDE)
        put(listOf("equals", "equal", "equal sign"), EQUALS)
        put(listOf("clear", "all clear"), CLEAR)
        put(listOf("point", "dot", "decimal", "decimal point"), POINT)
        put(listOf("backspace"), BACKSPACE)
        listOf("zero", "one", "two", "three", "four", "five", "six", "seven", "eight", "nine")
            .forEachIndexed { d, w -> put(listOf(w), listOf(d.toString())) }
        // Chinese
        put(listOf("加", "加上", "加号"), PLUS)
        put(listOf("减", "减去", "减号"), MINUS)
        put(listOf("乘", "乘以", "乘号"), TIMES)
        put(listOf("除", "除以", "除号"), DIVIDE)
        put(listOf("等于", "等号"), EQUALS)
        put(listOf("清除", "清零", "归零"), CLEAR)
        put(listOf("退格"), BACKSPACE)
        put(listOf("两"), listOf("2"))
        // Settings rows across locales
        put(listOf("Wi-Fi", "wifi", "WLAN", "无线局域网", "无线网", "无线网络"), WIFI)
        put(listOf("Bluetooth", "蓝牙"), BLUETOOTH)
        val digits = listOf(
            listOf("ぜろ", "れい", "ゼロ", "零", "〇"),
            listOf("いち", "一"),
            listOf("に", "二"),
            listOf("さん", "三"),
            listOf("よん", "し", "四"),
            listOf("ご", "五"),
            listOf("ろく", "六"),
            listOf("なな", "しち", "七"),
            listOf("はち", "八"),
            listOf("きゅう", "く", "九"),
        )
        digits.forEachIndexed { d, names -> put(names, listOf(d.toString())) }
    }

    /** Label candidates for a spoken target, or empty. */
    fun candidates(spoken: String): List<String> = TABLE[matchKey(spoken)].orEmpty()
}
