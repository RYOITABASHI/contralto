package dev.contralto.core.rules

import dev.contralto.core.Direction
import dev.contralto.core.i18n.Lang

/**
 * Simplified Chinese tier-0 phrases: the same intents as [JaIntents] (home, back, scroll, type, open URL, open /
 * launch, tap). Patterns run on [CommandText.clean] output (请 / 帮我 / 一下 / 吧 … already removed).
 *
 * 打开 means both "open" and "switch on": 打开蓝牙 is a request to turn Bluetooth on, not to tap the 蓝牙 row, so a
 * toggle-like target (and anything after 关闭) is left to the brain, where [dev.contralto.core.safety.ToggleGuard] lets
 * it flip the switch because the command asked for it.
 */
internal object ZhIntents {
    private val I = RegexOption.IGNORE_CASE

    private val HOME = Regex(
        "^(?:回到|返回|回|去|打开|显示)?(?:手机)?(?:主屏幕|主屏|主界面|桌面)$|^(?:回到|返回)(?:手机)?主页$" +
            "|^按(?:一下)?(?:主页|home)(?:键|按钮)?$",
        I,
    )
    private val BACK = Regex(
        "^(?:返回|后退|退回|回退)(?:到)?(?:上一(?:页|步|级|屏|个(?:页面|界面|画面)))?$" +
            "|^(?:回到|返回到?)上一(?:页|步|级|个(?:页面|界面|画面))$|^按(?:一下)?返回(?:键|按钮)?$",
        I,
    )
    private val SCROLL = Regex(
        "^(?:向|往)?(上|下|左|右)(?:滚动|滚|滑动|滑|翻)(?:一下|一点|一页|一些)?$" +
            "|^(?:滚动|滑动|翻页|往下翻|往下拉|下拉)(?:一下|一页)?$",
        I,
    )

    /** 「在搜索框里输入猫」: field 搜索, text 猫. */
    private val TYPE_INTO = Regex("^在(.{1,20}?)(?:输入框|搜索框|文本框|框|栏)(?:里面|里|中|内)?[，,]?\\s*(?:输入|键入|填写|填入)[:：]?\\s*(.+)$")
    /** 「输入猫到搜索框」. */
    private val TYPE_TO = Regex("^(?:输入|键入|填写|填入)[:：]?\\s*(.+?)\\s*(?:到|在|进)(.{1,20}?)(?:输入框|搜索框|文本框|框|栏)(?:里面|里|中|内)?$")
    private val TYPE = Regex("^(?:输入|键入|填写|填入|打字)[:：]?\\s*(.+)$")
    /** 「…，但不要提交」: a limit the user added (UserLimits applies it); never part of the text. */
    private val TYPE_LIMIT = Regex("\\s*[，,]?\\s*(?:但是?|可是)?\\s*(?:先)?(?:不要|别|不用|无需|请勿|不)\\s*(?:按)?(?:提交|发送|发出|保存|搜索|回车|确认)$")

    private val URL = IntentParser.URL.pattern
    private val OPEN_URL = Regex("^(?:(?:打开|访问|浏览|进入|前往|去)\\s*)?(?:网站|网页|网址)?\\s*($URL)\\s*(?:网站|网页)?$", I)
    private val IN_APP_OPEN_URL = Regex("^(?:用|在)\\s*(.{1,20}?)(?:应用)?(?:里面|里|中|上)?\\s*(?:打开|访问|浏览|进入)\\s*($URL)$", I)
    private val URL_IN_APP = Regex("^(?:打开|访问|浏览)\\s*($URL)\\s*(?:用|在)\\s*(.{1,20}?)(?:应用)?(?:里面|里|中|上)?$", I)

    private val LAUNCH = Regex("^(?:启动|运行)(?!\\s*(?:秒表|计时器|定时器|倒计时|闹钟))\\s*(.+?)(?:应用程序|应用|app)?$", I)
    private val OPEN = Regex("^(?:打开|开启|进入|切换到|转到|去|点开)\\s*(.+?)(?:应用程序|应用|app)?$", I)
    private val CLOSE = Regex("^(?:关闭|关掉|关上|停用|禁用|启用)")
    private val TAP = Regex(
        "^(?:点击|点按|轻点|轻触|点一下|按一下|点|按|选择|选中|选|触摸)\\s*(.+?)(?:按钮|图标|选项|标签页|标签|链接|菜单|项)?$",
        I,
    )

    /** Settings that 打开 / 开启 switches on: the brain flips them (ToggleGuard allows it), tier 0 must not tap the row. */
    private val TOGGLE_TARGET = Regex(
        "^(?:wlan|wi-?fi|无线网络?|无线局域网|蓝牙|bluetooth|飞行模式|手电筒|闪光灯|移动数据|数据流量|热点|个人热点|定位|位置信息|gps|" +
            "勿扰(?:模式)?|免打扰|深色模式|暗黑模式|夜间模式|护眼模式|省电模式|nfc|自动旋转|屏幕旋转|静音|振动|声音|铃声)$",
        I,
    )

    /** A target that is a question or needs judgement (「最便宜的」): the brain decides. */
    private val QUESTION = Regex("[?？]|什么|哪|怎么|怎样|如何|多少|几个|几点|谁|为什么|吗$|呢$|是否|最便宜|最新|最近|最贵|最好|最大|最小")
    /** A target that holds another step: 「设置然后点WLAN」「设置，打开显示」. */
    private val NESTED = Regex("然后|接着|之后|随后|[，,、;；]\\s*(?:再|并且?|然后)?\\s*$VERB|(?:并且?|再|和)\\s*$VERB")

    val table = IntentTable(
        Lang.ZH,
        listOf(
            PhraseRule(HOME) { _, _ -> Intent.Home },
            PhraseRule(BACK) { _, _ -> Intent.Back },
            PhraseRule(SCROLL) { m, _ -> Intent.Scroll(dir(m.groupValues[1])) },
            // Typing before open / tap: the text may hold any word.
            PhraseRule(TYPE_INTO) { m, _ -> type(m.groupValues[2], m.groupValues[1]) },
            PhraseRule(TYPE_TO) { m, _ -> type(m.groupValues[1], m.groupValues[2]) },
            PhraseRule(TYPE) { m, _ -> type(m.groupValues[1], null) },
            PhraseRule(OPEN_URL) { m, _ -> Intent.OpenUrl(m.groupValues[1], null) },
            PhraseRule(IN_APP_OPEN_URL) { m, _ -> Intent.OpenUrl(m.groupValues[2], m.groupValues[1].trim().ifEmpty { null }) },
            PhraseRule(URL_IN_APP) { m, _ -> Intent.OpenUrl(m.groupValues[1], m.groupValues[2].trim().ifEmpty { null }) },
            PhraseRule(CLOSE) { _, _ -> Intent.Unknown("toggle") },
            PhraseRule(LAUNCH) { m, t -> t.target(m.groupValues[1]) { Intent.Launch(it) } },
            PhraseRule(OPEN) { m, t ->
                if (TOGGLE_TARGET.matches(unquote(m.groupValues[1]))) Intent.Unknown("toggle")
                else t.target(m.groupValues[1]) { Intent.Open(it) }
            },
            PhraseRule(TAP) { m, t -> t.target(m.groupValues[1]) { Intent.Tap(it) } },
        ),
        TargetCheck(QUESTION, NESTED),
    )

    private fun dir(d: String): Direction = when (d) {
        "上" -> Direction.UP; "左" -> Direction.LEFT; "右" -> Direction.RIGHT; else -> Direction.DOWN
    }

    private fun type(rawText: String, field: String?): Intent {
        val text = unquote(rawText.replace(TYPE_LIMIT, ""))
        if (text.isEmpty()) return Intent.Unknown("empty text")
        return Intent.Type(text, field?.trim()?.ifEmpty { null })
    }

    /** Verbs that start a step (「…然后点WLAN」「…，打开显示」). Shared with the Chinese planner. */
    const val VERB = "(?:打开|点击|点按|点|按|输入|搜索|查找|滚动|滑动|启动|选择|返回|查看|看看|告诉|播放|拨打|打电话|发送|发|" +
        "关闭|开启|切换|进入|复制|粘贴|读|找|设置为|计算)"
}
