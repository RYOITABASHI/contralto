package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.rules.CommandText

/**
 * One yes per deletion. The owner agreed to a delete control, and the app itself then asks "Delete?": that is the same
 * deletion. Only for the very next action, only when a dialog with a way out has just opened, and never when the new
 * control takes more than was agreed to ("Delete all").
 */
object DeleteOnce {
    private val CANCEL = setOf("cancel", "no", "keep", "キャンセル", "いいえ", "やめる", "戻る", "取消", "否", "不删除")
    private val ALL = Regex("すべて|全て|全部|全件|\\ball\\b|\\bevery|所有|清空|空に|empty|初期化|リセット|reset|uninstall|アンインストール|卸载", RegexOption.IGNORE_CASE)

    private val CLOSES = Regex("/(?:touch_outside$|.*(?:close|cancel|dismiss))", RegexOption.IGNORE_CASE)

    /** [agreed]: the screen and the node the owner said yes to. */
    fun sameDeletion(agreed: Pair<ScreenSnapshot, Int>, action: Action, now: ScreenSnapshot): Boolean {
        val (before, id) = agreed
        if (action !is Action.ClickNode || now.packageName != before.packageName) return false
        val old = before.nodes.firstOrNull { it.id == id } ?: return false
        val new = now.nodes.firstOrNull { it.id == action.nodeId } ?: return false
        // The dialog and its button were not there before: not the next entry's bin in the same list.
        // A selection bar has its own "Cancel" (the system's file manager): then the dialog's one is at another place, and it
        // covers the control that was agreed to.
        val gone = now.nodes.none { it.visibleToUser && it.resourceId == old.resourceId && labels(it) == labels(old) && (old.resourceId != null || it.bounds == old.bounds) }
        if ((waysOut(now).keys - waysOut(before).keys).isEmpty() && !(gone && (waysOut(now).entries - waysOut(before).entries).isNotEmpty())) return false
        // The same kind of bin again, wherever it is: the next entry.
        if (new.resourceId != null && new.resourceId == old.resourceId) return false
        if (before.nodes.any { it.clickable && it.resourceId == new.resourceId && labels(it) == labels(new) && it.bounds == new.bounds }) return false
        val fresh = texts(now) - texts(before)
        return fresh.none(ALL::containsMatchIn) && labels(new).none(ALL::containsMatchIn)
    }

    /** What closes a question, and where it is. */
    private fun waysOut(s: ScreenSnapshot): Map<String, Set<Bounds>> = s.nodes.filter { it.visibleToUser && it.clickable }.flatMap { n ->
        (labels(n).map { CommandText.nfkc(it).trim().lowercase() }.filter { it in CANCEL } + listOfNotNull(n.resourceId?.takeIf { CLOSES.containsMatchIn(it) })).map { it to n.bounds }
    }.groupBy({ it.first }, { it.second }).mapValues { it.value.toSet() }
    private fun labels(n: UiNode) = listOfNotNull(n.text, n.contentDescription).filter { it.isNotBlank() }
    private fun texts(s: ScreenSnapshot) = s.nodes.filter { it.visibleToUser }.flatMap(::labels).toSet()
}
