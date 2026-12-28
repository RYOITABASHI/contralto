package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.rules.CommandText

/**
 * A finger on a point where the node list shows nothing. The list can be incomplete or old right after the keyboard closes: the
 * picture showed a send button that was not in it, a point was tapped, and the text went out unasked (virtual phone, 12-28).
 * Every check judges by the list, so nothing is known about such a press.
 */
object Unlisted {
    /** Larger than this part of the screen is the page behind, not a control. */
    private const val PAGE = 4

    fun at(a: Action, s: ScreenSnapshot): Boolean = when (a) {
        is Action.Tap -> at(s, a.x, a.y)
        is Action.LongPress -> at(s, a.x, a.y)
        else -> false
    }

    private fun at(s: ScreenSnapshot, x: Int, y: Int): Boolean = s.nodes.none { n ->
        n.visibleToUser && x >= n.bounds.left && x < n.bounds.right && y >= n.bounds.top && y < n.bounds.bottom &&
            n.bounds.width.toLong() * n.bounds.height * PAGE <= s.screenWidth.toLong() * s.screenHeight &&
            (n.clickable || n.editable || !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank())
    }

    private val RISKY = Regex(
        "削除|消し|消す|消去|捨て|破棄|取り消|買|購入|注文|支払|払|予約|申し込|申込|登録|解約|退会|" +
            "\\b(?:delet\\w*|remov\\w*|eras\\w*|discard\\w*|clear|wipe|trash|uninstall\\w*|buy\\w*|purchas\\w*|order\\w*|pay\\w*|book|reserv\\w*|subscrib\\w*|unsubscrib\\w*|sign up|cancel)\\b|" +
            "删|清空|清除|移除|购买|买|下单|付款|支付|预订|预约|订阅|注册|取消",
        RegexOption.IGNORE_CASE,
    )

    /** The owner's words ask for something that needs a yes or is never done: then no press without knowing what it hits. */
    fun risky(ownerWords: String): Boolean = RISKY.containsMatchIn(CommandText.nfkc(ownerWords))

    const val CHANGED = "NOT RUN: the screen was still changing, look again and use click_node"
    const val NOTHING = "NOT RUN: nothing is listed at that point, look again and use click_node"
}
