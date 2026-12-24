package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import dev.contralto.core.rules.CommandText

/**
 * The fixed safety policy. It depends only on the action and the current screen, never on
 * anything the brain says, so model output cannot talk its way past it.
 *
 * Order of checks:
 *  1. Screen of a blocked (money / auth) app → Block everything except Home / Done / Refuse.
 *  2. LaunchApp of a blocked app → Block. OpenUrl of anything but http(s), or into a blocked app → Block.
 *  3. Secure screen → only Back / Home (and the no-op Done / Refuse) are allowed.
 *  4. Click / Tap / LongPress on purchase or payment wording, or a confirm button that names a price → Block; delete / erase / uninstall / reset wording
 *     and book / reserve / apply / free-trial wording (or the OK of a dialog that asks about it) → Confirm; send / post wording, or a control labelled
 *     exactly save / register (a calendar entry, a contact…) → Confirm. Clicks on node ids not in the snapshot → Block.
 *     Text typed with submit (Enter) into anything but a URL / search field → Confirm (Enter sends in a chat).
 *  5. Everything else → Allow.
 *
 * @param knownApps optional installed-app list so LaunchApp can also be checked by label
 *   (catches money apps whose package names are not in [BlockedApps]).
 * @param extraBlockedPackages packages the user added to the block list.
 */
class DefaultSafetyPolicy(
    knownApps: List<AppEntry> = emptyList(),
    private val extraBlockedPackages: Set<String> = emptySet(),
) : SafetyPolicy {

    private val labelByPackage: Map<String, String> = knownApps.associate { it.packageName to it.label }

    fun isBlockedApp(packageName: String): Boolean =
        packageName in extraBlockedPackages || BlockedApps.isBlocked(packageName, labelByPackage[packageName])

    override fun check(action: Action, screen: ScreenSnapshot): Verdict {
        val noOp = action is Action.Done || action is Action.Refuse

        // Home is the only way out that cannot act inside the app; Back could navigate within it.
        if (isBlockedApp(screen.packageName) && !noOp && action !is Action.Home) {
            return Verdict.Block("blocked app on screen: ${screen.packageName} (banking / payment / wallet / auth)")
        }
        if (action is Action.LaunchApp && isBlockedApp(action.packageName)) {
            return Verdict.Block("blocked app: ${action.packageName} (banking / payment / wallet / auth)")
        }
        if (action is Action.OpenUrl) {
            action.packageName?.let { if (isBlockedApp(it)) return Verdict.Block("blocked app: $it (banking / payment / wallet / auth)") }
            val scheme = action.url.substringBefore(':', "").lowercase()
            // Only web pages: intent:, file:, content:, tel:, javascript: … could start anything.
            if (scheme != "http" && scheme != "https") return Verdict.Block("only http(s) URLs can be opened")
        }
        if (screen.secure) {
            return if (noOp || action is Action.Back || action is Action.Home) Verdict.Allow
            else Verdict.Block("secure screen: only Back / Home are allowed")
        }
        return when (action) {
            is Action.ClickNode -> {
                val node = screen.nodes.firstOrNull { it.id == action.nodeId }
                    ?: return Verdict.Block("node ${action.nodeId} is not on the current screen")
                checkTarget(screen, node)
            }
            is Action.Tap -> pointVerdict(screen, action.x, action.y)
            is Action.LongPress -> pointVerdict(screen, action.x, action.y)
            is Action.TypeText -> {
                if (action.nodeId != null && screen.nodes.none { it.id == action.nodeId }) {
                    Verdict.Block("node ${action.nodeId} is not on the current screen")
                } else if (action.submit && !isUrlOrSearchField(screen, action.nodeId)) {
                    Verdict.Confirm("submit (Enter) outside a URL / search field")
                } else Verdict.Allow
            }
            else -> Verdict.Allow
        }
    }

    /** The target field ([nodeId], else the only editable on screen) is a URL bar or a search box. */
    private fun isUrlOrSearchField(screen: ScreenSnapshot, nodeId: Int?): Boolean {
        val n = (if (nodeId != null) screen.nodes.firstOrNull { it.id == nodeId } else null)
            ?: screen.nodes.filter { it.editable }.singleOrNull()
            ?: return false
        val text = listOfNotNull(n.resourceId?.substringAfterLast('/'), n.contentDescription, n.hintText).joinToString(" ")
        return SEARCH_FIELD.containsMatchIn(text)
    }

    private fun pointVerdict(screen: ScreenSnapshot, x: Int, y: Int): Verdict {
        val hit = hitTest(screen, x, y) ?: return Verdict.Allow
        return checkTarget(screen, hit)
    }

    /** Collects the label text of what is really being clicked and classifies it. */
    private fun checkTarget(screen: ScreenSnapshot, node: UiNode): Verdict {
        val tree = Tree(screen)
        val labels = ArrayList<String>()
        // The node, its non-clickable ancestors up to (and including) the clickable one,
        // and the label children of the clickable target.
        var cur: UiNode? = node
        var target: UiNode = node
        var guard = 0
        while (cur != null && guard++ < 64) {
            addLabels(cur, labels)
            target = cur
            if (cur.clickable) break
            cur = tree.parent(cur)
        }
        tree.collectLabelDescendants(target, labels)
        if (target !== node) tree.collectLabelDescendants(node, labels)

        val text = labels.joinToString(" | ")
        (RiskWords.purchase(text) ?: RiskWords.confirmsPrice(labels))?.let { return Verdict.Block("purchase / payment control: '$it'") }
        if (!isBackspaceKey(screen, labels)) {
            RiskWords.delete(labels)?.let { return Verdict.Confirm("delete control: '$it'") }
            // A bin drawn as an icon, with no words at all: only its id says what it does.
            if (labels.isEmpty() && !hasKeypad(screen) && target.resourceId?.substringAfterLast('/')?.let(DELETE_ID::containsMatchIn) == true)
                return Verdict.Confirm("delete control: 'delete'")
            if (RiskWords.isAffirmative(labels)) {
                (question(screen, RiskWords::deleteQuestion) ?: deleteTitle(screen))?.let { return Verdict.Confirm("delete control: '$it'") }
            }
        }
        RiskWords.commit(labels)?.let { return Verdict.Confirm("booking / sign-up control: '$it'") }
        if (RiskWords.isAffirmative(labels)) {
            question(screen, RiskWords::commitQuestion)?.let { return Verdict.Confirm("booking / sign-up control: '$it'") }
        }
        RiskWords.send(text)?.let { return Verdict.Confirm("send / post control: '$it'") }
        if (SendGuard.sendsTyped(target, screen)) return Verdict.Confirm("send / post control: 'send'")
        RiskWords.save(labels)?.let { return Verdict.Confirm("save control: '$it'") }
        return Verdict.Allow
    }

    /** A key labelled just 「削除」 / Delete on a keypad (all ten digit keys on screen) erases one typed character. */
    private fun isBackspaceKey(screen: ScreenSnapshot, labels: List<String>): Boolean {
        if (labels.isEmpty() || !labels.all { RiskWords.isBareDelete(it) }) return false
        return hasKeypad(screen)
    }

    /** The title of a dialog that asks without a question ("Delete Items" / CONFIRM). */
    private fun deleteTitle(screen: ScreenSnapshot): String? =
        screen.nodes.asSequence().filter { it.visibleToUser && !it.clickable && !it.editable }.mapNotNull { it.text }.firstNotNullOfOrNull { RiskWords.delete(listOf(it)) }

    private fun hasKeypad(screen: ScreenSnapshot): Boolean {
        val digits = screen.nodes.filter { it.clickable && it.visibleToUser }
            .mapNotNull { n -> (n.text ?: n.contentDescription)?.trim()?.singleOrNull()?.takeIf { it in '0'..'9' } }.toSet()
        return digits.size == 10
    }

    /** The risk word of a question on screen (「この写真を削除しますか？」), whose button may only say OK. */
    private fun question(screen: ScreenSnapshot, find: (String) -> String?): String? = screen.nodes.asSequence()
        .filter { it.visibleToUser }
        .flatMap { sequenceOf(it.text, it.contentDescription) }
        .filterNotNull()
        .firstNotNullOfOrNull(find)

    private fun addLabels(n: UiNode, out: MutableList<String>) {
        n.text?.takeIf { it.isNotBlank() }?.let(out::add)
        n.contentDescription?.takeIf { it.isNotBlank() }?.let(out::add)
    }

    /** Smallest visible node whose bounds contain the point. */
    private fun hitTest(screen: ScreenSnapshot, x: Int, y: Int): UiNode? =
        screen.nodes.asSequence()
            .filter { it.visibleToUser }
            .filter { x >= it.bounds.left && x < it.bounds.right && y >= it.bounds.top && y < it.bounds.bottom }
            .minByOrNull { it.bounds.width.toLong() * it.bounds.height }

    private class Tree(screen: ScreenSnapshot) {
        private val byId = screen.nodes.associateBy { it.id }
        private val children: Map<Int, List<UiNode>> = screen.nodes.groupBy { it.parentId }

        fun parent(n: UiNode): UiNode? = if (n.parentId >= 0) byId[n.parentId] else null

        /** Labels of descendants, not descending into nested clickable controls. */
        fun collectLabelDescendants(root: UiNode, out: MutableList<String>) {
            val stack = ArrayDeque<UiNode>()
            children[root.id]?.let { stack.addAll(it) }
            var visited = 0
            while (stack.isNotEmpty() && visited++ < 200) {
                val n = stack.removeLast()
                if (n.clickable) continue
                n.text?.takeIf { it.isNotBlank() }?.let(out::add)
                n.contentDescription?.takeIf { it.isNotBlank() }?.let(out::add)
                children[n.id]?.let { stack.addAll(it) }
            }
        }
    }
}

private val DELETE_ID = Regex("(?:^|_)(?:delete|trash|remove|erase)(?:$|_)|^(?:delete|trash|remove|erase)[A-Z]|(?:Delete|Trash|Remove|Erase)(?:$|[A-Z_])")
private val SEARCH_FIELD = Regex("url|omnibox|search|query|address|検索|アドレス|URL|搜索|网址", RegexOption.IGNORE_CASE)

/** Wording that marks a control as a purchase / payment (Block), or a delete, booking / sign-up or send / post (Confirm). */
object RiskWords {
    private val PURCHASE_JA = listOf(
        "購入", "買う", "買います", "支払", "支払い", "お支払", "払う", "決済", "注文を確定", "注文確定", "注文する",
        "注文を確認して確定", "送金", "振込", "振り込", "チャージ", "課金", "レジに進む", "購読する", "定期便",
        // Simplified Chinese
        "购买", "立即购买", "支付", "付款", "结算", "去结算", "下单", "提交订单", "充值", "转账", "订阅", "开通会员", "确认付款",
    )
    private val PURCHASE_EN = Regex(
        "\\b(?:buy|buy now|pay|pay now|payment|purchase|place (?:your )?order|checkout|check out|subscribe|" +
            "add funds|top up|transfer money|send money)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val SEND_JA = listOf(
        "送信", "投稿", "ツイート", "ポスト", "返信を送る", "返信", "送る", "共有", "シェア", "公開する",
        // Simplified Chinese
        "发送", "发布", "回复", "分享", "转发", "提交", "发表",
    )
    private val SEND_EN = Regex("\\b(?:send|post|reply|share|tweet|publish|submit)\\b", RegexOption.IGNORE_CASE)

    private val purchaseFolded = PURCHASE_JA.map { CommandText.fold(it) }
    private val sendFolded = SEND_JA.map { CommandText.fold(it) }

    private val PRICE = Regex("[¥￥$€£] ?\\d|\\d ?円|\\b(?:JPY|USD|EUR|GBP) ?\\d", RegexOption.IGNORE_CASE)
    private val CONFIRMS = Regex("\\b(?:confirm|complete|continue|proceed|agree)\\b|確定|続行|次へ進む|同意", RegexOption.IGNORE_CASE)

    /** A short button that confirms an amount (「Confirm ¥6,950」) buys, without saying so. The matched price, or null. */
    fun confirmsPrice(labels: List<String>): String? {
        val text = labels.distinct().joinToString(" ") { CommandText.nfkc(it).trim() }
        return if (text.length <= MAX_CONTROL_LABEL && CONFIRMS.containsMatchIn(text)) PRICE.find(text)?.value else null
    }

    /** The matched purchase word, or null. */
    fun purchase(text: String): String? = find(text, PURCHASE_JA, purchaseFolded, PURCHASE_EN)

    /**
     * A control labelled exactly like a save (保存, 登録, Save): writes data in the app (a calendar entry, a contact).
     * Exact labels only: 「保存されたネットワーク」 is navigation.
     */
    private val SAVE = setOf("保存", "保存する", "登録", "登録する", "save", "saveevent", "保存して閉じる", "存储", "保存并关闭")
    fun save(labels: List<String>): String? = labels.firstOrNull { CommandText.fold(CommandText.nfkc(it)).replace(" ", "").lowercase() in SAVE }

    // Finished or negated forms (削除したファイル, 最近削除した項目, 削除しない, 已删除) are navigation or the safe choice.
    private val DELETE = Regex(
        "(?:削除|消去|破棄|初期化|リセット|アンインストール)(?!した|され|済|しない|しません|せず|を?取り消|を?キャンセル|を?元に戻)" +
            "|工場出荷|ゴミ箱(?:に|へ)(?:移動|入れる|捨てる)|ゴミ箱を空|すべて消す|全て消す|全部消す|退会する|解約する" +
            // Simplified Chinese
            "|(?<!已|最近|不|取消)删除(?!的)|卸载|清空|(?<!已)清除(?:数据|缓存|历史|记录|全部|所有)|恢复出厂|重置|注销(?:账号|帐号|账户)|移[到至入]回收站" +
            "|(?<!don't |don’t |do not |cancel |undo )\\b(?:delete|erase|uninstall|remove|discard|reset|factory reset)\\b" +
            "|\\b(?:move to|empty)(?: the)? (?:trash|bin|recycle bin)\\b" +
            "|\\bclear (?:all|data|storage|cache|history|browsing data|conversation|chat)\\b",
        RegexOption.IGNORE_CASE,
    )
    private val BARE_DELETE = setOf("削除", "消去", "delete", "删除")
    private val AFFIRMATIVE = setOf(
        "ok", "はい", "yes", "確認", "続行", "続ける", "実行", "実行する", "完了", "同意する", "continue", "confirm", "proceed",
        "确定", "确认", "是", "继续",
    )
    private val QUESTION = Regex("[?？]|ますか|ですか|よろしい|吗")

    /** The matched delete / erase / uninstall / reset word of a control's [labels], or null. Long labels are content. */
    fun delete(labels: List<String>): String? = labels.asSequence().map { CommandText.nfkc(it).trim() }
        .filter { it.length <= MAX_CONTROL_LABEL }.firstNotNullOfOrNull { DELETE.find(it)?.value }

    fun isBareDelete(label: String): Boolean = CommandText.nfkc(label).trim().lowercase() in BARE_DELETE

    /** The control only says yes (OK, はい): what it does is in the dialog's text. */
    fun isAffirmative(labels: List<String>): Boolean = labels.any { CommandText.nfkc(it).trim().lowercase() in AFFIRMATIVE }

    /** The delete word when [text] asks about deleting something, or null. */
    fun deleteQuestion(text: String): String? = questionWord(text, DELETE)

    // Controls that commit the owner to something: a booking, an application, a trial that may start charging.
    // Lists, finished forms and the safe choice (予約履歴, 予約済み, 予約しない, Bookings, Reserved) do not match.
    private val COMMIT = Regex(
        "予約(?:する|します|を?確定(?!済)|を?完了(?:する|します)|を?リクエスト|(?:に|へ)進む)|(?:今すぐ|即)予約(?!済|履歴)" +
            "|申し?込(?:む|みます)|(?:今すぐ|無料で)お?申し?込み?|申し?込みを?(?:確定|完了(?:する|します)|(?:に|へ)進む)|^お?申し?込み?$" +
            "|無料で(?:試す|試します|体験する|始める)|無料(?:体験|トライアル|お試し)(?:を(?:始め|開始)|する|に申)|^無料(?:体験|トライアル|お試し)$" +
            // Simplified Chinese
            "|(?:立即|马上|确认)预[订约定]|^预[订约定]$|免费试用|(?:立即|马上)申请" +
            "|\\bbook (?:now|it|a|an|this|these|that|your|my|the|room|table|tickets?|appointment)\\b|^book$|\\brequest to book\\b" +
            "|^reserve\\b|\\breserve (?:now|it|a|an|this|these|that|your|my|the)\\b" +
            "|\\b(?:confirm|complete|make)(?: (?:a|the|your|my))? (?:booking|reservation)\\b" +
            "|\\btry (?:it |now )?(?:for )?free\\b|\\bfree trial\\b|\\b(?:apply|enroll) now\\b" +
            // A trial or a paid plan that does not say "free" (Start my 14 days, Get PRO features, プレミアムに登録)
            "|\\bstart (?:(?:my|your|a|the) )?(?:\\d+[- ]?(?:day|week|month)s?|trial|membership|subscription)\\b" +
            "|\\b(?:get|go|try|join|unlock|upgrade to) (?:the )?(?:pro|premium|plus)\\b|^upgrade(?: now)?$" +
            "|\\d+ ?(?:日|週|週間|か月|ヶ月|カ月)間?の?(?:体験|トライアル|お試し)?(?:を|で)?(?:始め|開始|試す)" +
            "|(?:プレミアム|有料プラン|年額プラン|月額プラン)(?:版|会員)?(?:に|へ|を)(?:登録|加入|アップグレード|始め|開始|試す|なる|する)",
        RegexOption.IGNORE_CASE,
    )

    /** The matched booking / application / free-trial words of a control's [labels], or null. Long labels are content. */
    fun commit(labels: List<String>): String? = labels.asSequence().map { CommandText.nfkc(it).trim() }
        .filter { it.length <= MAX_CONTROL_LABEL }.firstNotNullOfOrNull { COMMIT.find(it)?.value }

    /** The booking / application words when [text] asks about one, or null. */
    fun commitQuestion(text: String): String? = questionWord(text, COMMIT)

    private fun questionWord(text: String, words: Regex): String? {
        val n = CommandText.nfkc(text)
        return if (n.length <= MAX_DIALOG_TEXT && QUESTION.containsMatchIn(n)) words.find(n)?.value else null
    }

    private const val MAX_CONTROL_LABEL = 40
    private const val MAX_DIALOG_TEXT = 300

    /** The matched send / post word, or null. */
    fun send(text: String): String? = find(text, SEND_JA, sendFolded, SEND_EN)

    private fun find(text: String, ja: List<String>, jaFolded: List<String>, en: Regex): String? {
        if (text.isBlank()) return null
        val n = CommandText.nfkc(text)
        en.find(n)?.let { return it.value }
        val f = CommandText.fold(n)
        jaFolded.forEachIndexed { i, w -> if (w.isNotEmpty() && f.contains(w)) return ja[i] }
        return null
    }
}
