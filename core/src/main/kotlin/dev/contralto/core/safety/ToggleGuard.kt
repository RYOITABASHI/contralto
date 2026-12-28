package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.CommandText

/**
 * Model output must not change a setting the user did not ask to change.
 *
 * Seen on the Fold6: for 「Wi-Fiはオンになってる？」 the brain clicked the Wi-Fi switch, which turned Wi-Fi off.
 * The SafetyPolicy judges an action against the screen only; this guard adds the one fact it lacks, the user's
 * command: a brain action that would flip a toggle (switch, checkbox, radio button), move a slider, or click a row
 * that contains one, is not executed unless the command itself asks for a change (オンにして, 切り替えて, …).
 * Deterministic: it depends on the command text and the screen, never on what the model says.
 */
object ToggleGuard {
    /** What 打开 switches on (打开设置 opens an app; 打开蓝牙 turns Bluetooth on). */
    private const val ZH_SWITCHABLE = "(?:wlan|wi-?fi|无线|蓝牙|bluetooth|飞行模式|手电筒|闪光灯|移动数据|数据流量|热点|定位|位置|gps|" +
        "勿扰|免打扰|深色|暗黑|夜间|护眼|省电|nfc|自动旋转|屏幕旋转|静音|振动|铃声)"
    private val CHANGE = Regex(
        "オン|おん(?:に|へ)|オフ|おふ|切り替|切りかえ|切替|きりかえ|有効|無効|にして|にする|に変え|に変更|変更|変えて|かえて|" +
            "上げて|下げて|あげて|さげて|明るく|暗く|大きく|小さく|チェック|選んで|選択|" +
            "\\boff\\b|enable|disable|toggle|turn|switch|check|select|\\bset\\b|" +
            "开启|关闭|关掉|关上|启用|停用|禁用|切换|调高|调低|调大|调小|调亮|调暗|设为|设置为|改为|改成|选中|勾选|打开\\s*$ZH_SWITCHABLE",
        RegexOption.IGNORE_CASE,
    )
    private val TOGGLE_CLASS = Regex("(?:Switch|CheckBox|ToggleButton|CompoundButton|RadioButton|SeekBar|Slider|RatingBar)$")
    private val SLIDER_CLASS = Regex("(?:SeekBar|Slider|RatingBar)$")
    private val TOGGLE_ID = Regex("(?:switch|toggle|checkbox|seekbar|slider)", RegexOption.IGNORE_CASE)

    /** An explicit request form: 「…にして」「…してくれる？」「切り替えて」. */
    private val REQUEST = Regex(
        "にして|にする|して(?:くれ|ください|下さい|ほしい|欲しい|もらえ)|変えて|かえて|切り替えて|切りかえて|上げて|下げて|" +
            "^(?:please\\s+)?(?:turn|switch|enable|disable|toggle|set)\\b|" +
            // 「打开蓝牙」「帮我把WLAN关掉」, not 「打开着吗」-style questions (no 吗 / 呢 / ？ at the end).
            "^(?:请|帮我|麻烦你?)?(?:打开\\s*$ZH_SWITCHABLE|开启|关闭|关掉|关上|启用|停用|禁用|切换|调高|调低|调大|调小|调亮|调暗|" +
            "把.{1,20}?(?:打开|开启|关闭|关掉|关上|切换|调|设|改))(?!.*(?:吗|呢|[?？])\\s*$)",
        RegexOption.IGNORE_CASE,
    )
    /** The command ends by asking to show or open a page / screen / settings. */
    private val SHOW_PAGE = Regex(
        "(?:画面|ページ|設定|項目|メニュー|ところ|とこ|場所)(?:を|まで|に|だけ)?\\s*(?:出し|開い|ひらい|見せ|表示し|移動し|行っ|連れてっ|連れて行っ)(?:て|といて)" +
            "(?:くれ(?:る|ます|ない|ませんか)?|ください|下さい|(?:ほしい|欲しい)[^、。]{0,6}|もらえ(?:る|ます|ない|ませんか)?|ちょうだい)?[。.!！?？\\s]*$|" +
            "どの(?:画面|ページ|設定)[^、。]{0,14}[。.!！?？\\s]*$|" +
            // 「…できる画面が見たい」「…するところはどこ？」「…の画面お願いします」「…できる画面ある？」
            "(?:画面|ページ|設定|項目|メニュー|ところ|とこ|場所)(?:が|を|は|に|へ|って|も)?\\s*(?:(?:見|確認し|確かめ|開き|行き)たい[^、。]{0,8}|どこ[^、。]{0,6}|" +
            "お願い[^、。]{0,5}|(?:ある|あります|ない|ありません)(?:か|かな|の|よね)?)[。.!！?？\\s]*$|" +
            "^(?:please\\s+|can you\\s+|could you\\s+)?(?:show|open|take|bring|go)\\b.*\\b(?:page|screen|settings?|menu|where)\\b|" +
            "(?:打开|显示|进入|调出|找到).*(?:页面|界面|画面|设置)[。.!！?？\\s]*$",
        RegexOption.IGNORE_CASE,
    )
    /** With [SHOW_PAGE], only a change said as its own request counts: 「Wi-Fiをオンにして設定を開いて」, "turn on … and open …". */
    private val SPOKEN_CHANGE = Regex(
        "(?:に|く)して(?!いる|ある)|切り替えて|切りかえて|変更して|変えて|かえて|上げて|下げて|" +
            "\\b(?:turn|switch|enable|disable|toggle|set)\\b.*\\b(?:and|then)\\b|(?:开启|关闭|关掉|切换|调高|调低|调大|调小).*(?:并|然后|再|后)",
        RegexOption.IGNORE_CASE,
    )
    /** A question about the state: 「オンになってる？」「有効ですか」「教えて」. */
    private val QUESTION = Regex(
        "[?？]\\s*$|なってる|なっている|なってます|ですか|ますか|でしょうか|教えて|確認して|見て|か\\s*$|" +
            "^(?:is|are|what|which|where|how|does|do)\\b|\\b(?:check|see|find out)\\s+(?:if|whether)\\b|\\bwhether\\b|\\btell me\\b|" +
            "吗\\s*$|呢\\s*$|是否|有没有|是不是|开着没|开了没|告诉我|看看|查看|确认一下|检查一下",
        RegexOption.IGNORE_CASE,
    )

    /** The command ends by asking to see a page / screen / settings (it may ask for a change as well: [asksForChange]). */
    fun asksForPage(command: String): Boolean = SHOW_PAGE.containsMatchIn(CommandText.nfkc(command))

    /**
     * True when the command asks to change something (so a toggle may be the point). A question about a state
     * (「Wi-Fiはオンになってる？」) is not, although it names オン.
     */
    fun asksForChange(command: String): Boolean {
        val c = CommandText.nfkc(command)
        // 「文字が小さくて読みにくいのを直せる画面を出して」 asks to see a page; 小さく only describes the problem.
        // (Device, 12-20: it counted as a request and the model enlarged the owner's text.)
        if (SHOW_PAGE.containsMatchIn(c)) return SPOKEN_CHANGE.containsMatchIn(c)
        if (REQUEST.containsMatchIn(c)) return true
        if (QUESTION.containsMatchIn(c)) return false
        return CHANGE.containsMatchIn(c)
    }

    // ---- Choosing inside a task (owner's decision, 2026-12-23): "add an expense in Health Care" needs the category chip.
    /** One of several, or a tick in a form. */
    private val CHOICE_CLASS = Regex("(?:RadioButton|CheckBox|CheckedTextView|Chip|CardView|TabView)$")
    private val SWITCH_CLASS = Regex("(?:Switch|SwitchCompat|SwitchMaterial|ToggleButton|SeekBar|Slider|RatingBar)$")
    private val SWITCH_ID = Regex("(?:switch|toggle|seekbar|slider)", RegexOption.IGNORE_CASE)
    /** The row that holds filter chips (Files: search_chip_group, Contacts: chip_group). */
    private val CHIP_GROUP_ID = Regex("chip_?group|chips_?(?:container|row|group)", RegexOption.IGNORE_CASE)
    private val CHIP_CLASS = Regex("(?:^|\\.)(?:CompoundButton|Button|Chip)$")
    /** The hour, the minute, AM / PM of a time picker. */
    private val TIME_PART = Regex("\\d{1,2}|a\\.?m\\.?|p\\.?m\\.?|午前|午後|上午|下午", RegexOption.IGNORE_CASE)
    /** A button that only opens a list, although its id says toggle (a camera's MODE LIST, its FILMSTRIP). */
    private val OPENS_LIST = Regex("\\b(?:list|menu|filmstrip|gallery)\\b|一覧|ギャラリー|相册|リスト|メニュー|列表|菜单", RegexOption.IGNORE_CASE)
    private val SETTINGS_APP = Regex("setting|systemui|permissioncontroller|packageinstaller|^android$|^com\\.google\\.android\\.gms$|^com\\.samsung\\.android\\.lool$", RegexOption.IGNORE_CASE)
    private val SETTINGS_PAGE = Regex("setting|preference", RegexOption.IGNORE_CASE)

    /** The command gives work to do, it does not only ask how something is or to see a page. */
    fun asksForWork(command: String): Boolean = CommandText.nfkc(command).let { !SHOW_PAGE.containsMatchIn(it) && !QUESTION.containsMatchIn(it) }

    /**
     * Whether [action] must not run. [mayChange]: the owner asked for a change ([asksForChange]). [mayChoose]: the owner gave
     * work to do ([asksForWork]), so choices in an ordinary app are part of it. Never on settings pages and system screens,
     * and on / off switches and sliders stay guarded everywhere; so does what cannot be told apart from a switch.
     */
    fun blocks(action: Action, screen: ScreenSnapshot, mayChange: Boolean, mayChoose: Boolean): Boolean =
        !mayChange && changesSetting(action, screen, mayChoose && !isSettings(screen))

    private fun isSettings(s: ScreenSnapshot) = s.packageName.isBlank() || SETTINGS_APP.containsMatchIn(s.packageName) ||
        s.activityName?.substringAfterLast('.')?.let(SETTINGS_PAGE::containsMatchIn) == true

    private fun isChoice(n: UiNode): Boolean {
        val label = (n.text ?: n.contentDescription).orEmpty().trim()
        val cls = n.className.orEmpty()
        if (SWITCH_CLASS.containsMatchIn(cls)) return false
        if (n.checked != null && TIME_PART.matches(label)) return true
        if (n.resourceId?.substringAfterLast('/')?.let(SWITCH_ID::containsMatchIn) == true) return n.checked == null && OPENS_LIST.containsMatchIn(label)
        return CHOICE_CLASS.containsMatchIn(cls)
    }

    /**
     * A filter ("Images", "Audio") in a row of chips: it narrows what is listed and changes no setting. Only with a label,
     * directly in a group named as chips, beside another one; a switch by class or id is never one.
     */
    private fun isFilterChip(n: UiNode, byId: Map<Int, UiNode>, screen: ScreenSnapshot): Boolean {
        fun chip(c: UiNode) = c.checked != null && c.className?.let(CHIP_CLASS::containsMatchIn) == true && !(c.text ?: c.contentDescription).isNullOrBlank() &&
            c.resourceId?.substringAfterLast('/')?.let(SWITCH_ID::containsMatchIn) != true
        val row = byId[n.parentId] ?: return false
        return chip(n) && row.resourceId?.substringAfterLast('/')?.let(CHIP_GROUP_ID::containsMatchIn) == true &&
            screen.nodes.any { it.id != n.id && it.parentId == row.id && chip(it) }
    }

    /** True when [action] on [screen] would flip a toggle, move a slider, or click a row that holds one; with [choicesAllowed] without mere choices. */
    fun changesSetting(action: Action, screen: ScreenSnapshot, choicesAllowed: Boolean = false): Boolean {
        val byId = screen.nodes.associateBy { it.id }
        fun isToggle(n: UiNode) = looksLikeToggle(n) && !(choicesAllowed && (isChoice(n) || isFilterChip(n, byId, screen)))
        if (action is Action.Swipe) {
            // A swipe moves a slider only when it starts on one; on a list row (even one with a switch) it scrolls.
            var n: UiNode? = hit(screen, action.x1, action.y1)
            var g = 0
            while (n != null && g++ < 64) {
                if (n.className?.let { SLIDER_CLASS.containsMatchIn(it) } == true) return true
                n = if (n.parentId >= 0) byId[n.parentId] else null
            }
            return false
        }
        val target: UiNode = when (action) {
            is Action.ClickNode -> screen.nodes.firstOrNull { it.id == action.nodeId }
            is Action.Tap -> hit(screen, action.x, action.y)
            is Action.LongPress -> hit(screen, action.x, action.y)
            else -> null
        } ?: return false
        // The node, its ancestors up to (and including) the clickable one, and everything inside that clickable one.
        var cur: UiNode? = target
        var clickable: UiNode = target
        var guard = 0
        while (cur != null && guard++ < 64) {
            if (isToggle(cur)) return true
            clickable = cur
            if (cur.clickable) break
            cur = if (cur.parentId >= 0) byId[cur.parentId] else null
        }
        // Only a row-sized clickable holds "its" switch; a list, a pane or the root holds every row's switch.
        val area = clickable.bounds.width.toLong() * clickable.bounds.height
        if (!clickable.clickable || area * 4 > screen.screenWidth.toLong() * screen.screenHeight) return false
        val children = screen.nodes.groupBy { it.parentId }
        if (stepsASlider(clickable, byId, children)) return true
        val stack = ArrayDeque(children[clickable.id].orEmpty())
        var seen = 0
        while (stack.isNotEmpty() && seen++ < 200) {
            val n = stack.removeLast()
            if (n.visibleToUser && isToggle(n)) return true
            children[n.id]?.let { stack.addAll(it) }
        }
        return false
    }

    /** A − / ＋ button next to a slider (text size, volume): it has a slider beside it, within two levels, and is not a row itself. */
    private fun stepsASlider(button: UiNode, byId: Map<Int, UiNode>, children: Map<Int, List<UiNode>>): Boolean {
        var box = byId[button.parentId] ?: return false
        repeat(2) {
            val near = children[box.id].orEmpty()
            val sliders = (near + near.flatMap { children[it.id].orEmpty() }).filter { it.visibleToUser && it.className?.let { c -> SLIDER_CLASS.containsMatchIn(c) } == true }
            // On the slider's own line: a row above or below it in the same list is something else.
            if (sliders.any { s -> button.bounds.bottom > s.bounds.top && button.bounds.top < s.bounds.bottom }) return true
            box = byId[box.parentId] ?: return false
        }
        return false
    }

    private fun looksLikeToggle(n: UiNode): Boolean =
        n.checked != null ||
            n.className?.let { TOGGLE_CLASS.containsMatchIn(it) } == true ||
            n.resourceId?.substringAfterLast('/')?.let { TOGGLE_ID.containsMatchIn(it) } == true

    private fun hit(s: ScreenSnapshot, x: Int, y: Int): UiNode? = dev.contralto.core.rules.Covered.hit(s, x, y)
}
