package dev.contralto.core.ask

import dev.contralto.core.Action
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.CommandText
import dev.contralto.core.safety.ToggleGuard

/** One thing on a screen as the model sees it. [parts]: its texts one by one (a row of a list holds several). */
data class ScreenLine(val id: Int, val kind: Kind, val parts: List<String>) {
    enum class Kind { FIELD, BUTTON, ROW, TEXT }
    val text: String get() = parts.joinToString(" | ")
}

/** Any app's screen as lines, and what may never be pressed there. Nothing in here knows an app or a layout. */
object ScreenLines {
    private const val CONTROL = 40
    private val I = RegexOption.IGNORE_CASE

    /** Functions that write, send, remove, change or buy something, or lead out of reading. Wording of functions, not of apps. */
    private const val WORDS = "返信|転送|削除|ごみ箱|ゴミ箱|アーカイブ|送信|作成|新規|スター|選択|迷惑|ブロック|報告|購読|配信停止|移動|既読|未読|空にする|インストール|ダウンロード|添付|購入|同意|許可|有効|オンにする|設定|アカウント|ログ(?:イン|アウト)|サイン(?:イン|アウト)|スヌーズ|並べ替え|ピン留め|ミュート|元に戻す|ラベル" +
        "|\\b(?:reply|forward|delete|remove|trash|archive|send|compose|new (?:mail|message|e-?mail)|write|star|flag|select|spam|junk|block|report|(?:un)?subscribe|move|mark|read/unread|empty|install|download|attach\\w*|buy|accept|agree|allow|enable|turn on|settings?|account|(?:sign|log) (?:in|out)|snooze|sort|pin|mute|undo|label|print|share)\\b" +
        "|回复|转发|删除|垃圾|归档|发送|写邮件|新建|星标|选择|举报|退订|订阅|移[到动至]|标记|已读|未读|下载|附件|购买|同意|允许|开启|设置|账[户号]|登录|退出|置顶|排序"
    private val NEVER = Regex(WORDS, I)
    private val NEVER_ALONE = Regex("(?:(?:全員に|すべて|全て)?(?:$WORDS)(?:する| all| to all)?|広告|スポンサー|\\bads?|sponsored|广告)", I)
    private val LINK = Regex("^(?:https?://|www\\.|mailto:|tel:)", I)
    private val FILE = Regex("^.{1,120}\\.(?:pdf|docx?|xlsx?|pptx?|zip|ics|vcf|csv|txt|html?|eml|jpe?g|png|gif|heic|mp[34]|mov|apk)\\b.{0,24}$|^.{0,120}\\b\\d+(?:[.,]\\d+)? ?(?:KB|MB|kB|バイト)\\b.{0,24}$", I)

    private val DATE = Regex("\\d{1,2}\\s?[:/月.]\\s?\\d{1,2}|\\b[A-Z][a-z]{2}\\.? \\d{1,2}\\b|\\b\\d{1,2} [A-Z][a-z]{2}\\b|昨日|昨天|yesterday|[月火水木金土日]曜|^[月火水木金土日]$", I)

    /** The screen from top to bottom. A clickable view carries the texts inside it; controls that may not be pressed are left out. */
    fun of(s: ScreenSnapshot): List<ScreenLine> {
        val tree = ScreenTree(s)
        val covered = HashSet<Int>()
        val out = ArrayList<ScreenLine>()
        for (n in AskScreens.visible(s)) {
            if (n.editable || n.clickable && !inWeb(tree, n)) {
                val parts = parts(tree, n)
                covered += inner(tree, n).map { it.id }
                val bar = AskScreens.isSearchBar(tree, n)
                when {
                    n.editable && !bar -> out += ScreenLine(n.id, ScreenLine.Kind.FIELD, listOf(AskScreens.typed(n).ifEmpty { "(empty) ${n.hintText ?: n.contentDescription.orEmpty()}".trim() }))
                    parts.isEmpty() || never(s, tree, n) != null -> {}
                    else -> out += ScreenLine(n.id, if (isMailRow(s, tree, n)) ScreenLine.Kind.ROW else ScreenLine.Kind.BUTTON, parts)
                }
            } else if (n.id !in covered) {
                // A view around others often repeats their texts.
                val t = AskScreens.label(n).trim()
                if (t.isNotEmpty() && tree.subtree(n).drop(1).none { c -> c.visibleToUser && AskScreens.label(c).trim().let { it.isNotEmpty() && it in t } }) out += ScreenLine(n.id, ScreenLine.Kind.TEXT, listOf(CommandText.nfkc(t)))
            }
        }
        return out
    }

    private fun inWeb(tree: ScreenTree, n: UiNode) = AskScreens.isWeb(n) || tree.ancestors(n).any { AskScreens.isWeb(it) }

    /** What belongs to [n]: the views below it, without controls of their own. */
    private fun inner(tree: ScreenTree, n: UiNode): List<UiNode> = tree.subtree(n).drop(1).filter { c ->
        c.visibleToUser && !c.clickable && !c.editable && tree.ancestors(c).takeWhile { it.id != n.id }.none { it.clickable || it.editable }
    }

    private fun parts(tree: ScreenTree, n: UiNode): List<String> {
        val below = inner(tree, n).map { CommandText.nfkc(AskScreens.label(it)).trim() }.filter { it.isNotEmpty() }.distinct()
        val own = CommandText.nfkc(AskScreens.label(n)).trim()
        // Some rows say everything once more in a text of their own.
        return if (own.isEmpty() || below.size > 1) below.ifEmpty { listOf(own).filter { it.isNotEmpty() } } else (listOf(own) + below).distinct()
    }

    /** Wording of a function, like the star that every row of a list carries. */
    fun isFunction(t: String): Boolean = t.length <= CONTROL && NEVER.containsMatchIn(t)

    /** Something with content (a mail, a folder with its count), not a control: wide, and several texts or a long one. */
    private fun isRow(s: ScreenSnapshot, tree: ScreenTree, n: UiNode): Boolean {
        val p = parts(tree, n)
        return !n.editable && (p.size > 2 || n.className?.contains("Button") != true) && n.bounds.width >= s.screenWidth * 0.3 && (p.size > 1 || p.any { it.length > CONTROL })
    }

    /** A dated item within a list, rather than a wide control elsewhere on the screen. */
    fun isMailRow(s: ScreenSnapshot, tree: ScreenTree, n: UiNode): Boolean =
        isRow(s, tree, n) && parts(tree, n).any { DATE.containsMatchIn(it) } &&
            tree.ancestors(n).any { it.scrollable || it.className?.let(LIST::containsMatchIn) == true }

    private val LIST = Regex("(?:RecyclerView|ListView)$")

    /** Why [n] is never pressed, or null. Depends on the screen only. */
    fun never(s: ScreenSnapshot, tree: ScreenTree, n: UiNode): String? {
        if (!n.clickable || !n.enabled || !n.visibleToUser) return "it cannot be pressed"
        if (inWeb(tree, n)) return "it is part of a mail"
        val parts = parts(tree, n)
        val all = parts + listOfNotNull(n.contentDescription, n.text).map { CommandText.nfkc(it).trim() }
        if (all.all { it.isEmpty() }) return "it does not say what it does"
        if (all.any { LINK.containsMatchIn(it) } || parts.any { FILE.matches(it) } && !(isRow(s, tree, n) && parts.size > 2)) return "links and attachments are not opened"
        // A row with a date is a mail, also when its subject is 「報告」 or its state 「未読」.
        val dated = isRow(s, tree, n) && parts.size > 1 && parts.any { it.length <= CONTROL && DATE.containsMatchIn(it) }
        if (!dated && all.any { NEVER_ALONE.matches(it) } || !isRow(s, tree, n) && all.any { it.length <= CONTROL * 2 && NEVER.containsMatchIn(it) }) return NOT_READING
        // A star or a check box with its own tap does not move when the row around it is pressed; one without does.
        val own = tree.subtree(n).filter { it.id != n.id && (it.clickable || tree.ancestors(it).takeWhile { a -> a.id != n.id }.any { a -> a.clickable }) }.map { it.id }.toSet()
        if (ToggleGuard.changesSetting(Action.ClickNode(n.id), s.copy(nodes = s.nodes.filter { it.id !in own }))) return NOT_READING
        return null
    }

    const val NOT_READING = "it is not for reading"
}
