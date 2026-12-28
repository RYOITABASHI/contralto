package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.LoopReply
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.brain.ActionTrail
import dev.contralto.core.collect.BrowserPolicy
import dev.contralto.core.rules.CommandText

/**
 * Sending a message on a model's proposal. The model only presses the button; everything that matters is read from the
 * screen by code: who the open chat is with, and what the input field holds. The owner hears exactly that, and right before
 * the press it is read again ([same]). Whatever cannot be read for sure is not sent.
 *
 * On top of [DefaultSafetyPolicy], never instead of it.
 */
object SendGuard {
    sealed interface Look {
        /** Not a send. */
        data object No : Look
        /** A send that must not happen; [note] is for the model. [ask]: only the owner can settle it. */
        data class Refused(val code: String, val note: String, val ask: Boolean = false) : Look
        data class Ready(val recipient: String, val group: Boolean, val text: String, val packageName: String, val click: Action.ClickNode) : Look
        /** The submit button of a web form the owner asked to fill in: the owner is asked, with [texts] as they stand in it. */
        data class Form(val texts: List<String>, val click: Action.ClickNode) : Look
    }

    /** What is known about the command. */
    class Context(
        /** The command and the owner's answers: the only words that can name a recipient or ask for sending. */
        val ownerWords: String,
        /** The model's "to", or null. */
        val to: String?,
        /** Title of the chat that was open when the command started, or null. */
        val startedIn: String?,
        /** Names in the lists of this app seen during the command ([names]). */
        val others: Set<String>,
        /** The owner was asked and answered. */
        val asked: Boolean,
    )

    const val MAX_TEXT = 400

    fun look(a: Action, s: ScreenSnapshot, c: Context): Look {
        val field = messageFields(s)
        val node = when (a) {
            is Action.ClickNode -> s.nodes.firstOrNull { it.id == a.nodeId }?.let { control(it, s) }
            is Action.Tap -> { if (asksToSend(c.ownerWords) && blind(a, s)) return if (field.any { beside(a.x, a.y, it) }) POINT else UNLISTED
                hit(s, a.x, a.y) ?: return if (field.any { beside(a.x, a.y, it) }) POINT else Look.No }
            is Action.LongPress -> if (asksToSend(c.ownerWords) && blind(a, s)) return UNLISTED else hit(s, a.x, a.y)?.takeIf { isSend(it, s, field) }?.let { return POINT } ?: return Look.No
            is Action.TypeText -> return if (a.submit && !isSearch(target(a, s))) Look.Refused("enter", "NOT RUN: type without submit, then press the button") else Look.No
            else -> return Look.No
        } ?: return Look.No
        if (!isSend(node, s, field)) return Look.No

        form(node, s, c, field)?.let { return it }
        if (!asksToSend(c.ownerWords) || UserLimits.forbidsSubmit(c.ownerWords)) return Look.Refused("not_asked", "NOT RUN: the owner did not ask to send anything")
        val f = field.singleOrNull() ?: return Look.Refused("field", "NOT RUN: there must be exactly one filled message field")
        val text = f.text!!
        if (text.length > MAX_TEXT) return Look.Refused("long", "NOT RUN: the message is too long to read out, shorten it")
        val title = title(s, f) ?: return Look.Refused("title", "NOT RUN: cannot read who this chat is with")
        recipient(title, c)?.let { return it }
        return Look.Ready(title, isGroup(title), text, s.packageName, Action.ClickNode(node.id))
    }

    private val FORM = Regex("(?<![ァ-ヶー])(?:入力|記入|送信|登録|応募|予約|申請|申込|問い合わせ)?フォーム(?![ァ-ヶー])|アンケート|\\b(?:forms?|questionnaire|survey)\\b|表单|问卷", RegexOption.IGNORE_CASE)
    private val FILLS = Regex("入力|記入|書|答え|回答|送信|\\b(?:enter|fill|type|write|put|answer|complete|submit|send)\\b|填|输入|提交", RegexOption.IGNORE_CASE)
    private val SUBMITS = Regex("送信|提出|提交|\\bsubmit\\b", RegexOption.IGNORE_CASE)
    private const val MAX_FORM_BUTTON = 20

    /** The owner's own words ask to fill in a form. */
    fun asksToFillForm(ownerWords: String): Boolean = CommandText.nfkc(ownerWords).let { FORM.containsMatchIn(it) && FILLS.containsMatchIn(it) }

    /**
     * [Look.Form], or why not; null: no form, the rules for messages hold. Only in a browser, on a page whose address can be
     * read and is no mail, chat, account or money site, and only a button that says "submit" itself.
     */
    private fun form(n: UiNode, s: ScreenSnapshot, c: Context, filled: List<UiNode>): Look? {
        if (c.to != null || !BrowserPolicy.isBrowser(s.packageName) || !asksToFillForm(c.ownerWords) || UserLimits.forbidsSubmit(c.ownerWords)) return null
        val label = labels(n, s).joinToString(" ")
        if (label.length > MAX_FORM_BUTTON || !SUBMITS.containsMatchIn(label)) return null
        return when (BrowserPolicy.skipReason(s)) {
            null -> Look.Form(filled.map { it.text!!.trim() }, Action.ClickNode(n.id))
            "no-url" -> Look.Refused("no_address", "NOT RUN: the page's address must be on the screen, scroll up a little")
            else -> null
        }
    }

    /** The same button of the same form on a screen read later, or null when anything has changed. */
    fun same(r: Look.Form, before: ScreenSnapshot, now: ScreenSnapshot): Action.ClickNode? {
        if (now.secure || now.packageName != before.packageName || BrowserPolicy.skipReason(now) != null) return null
        if (BrowserPolicy.urlNode(now)?.text != BrowserPolicy.urlNode(before)?.text) return null
        if (messageFields(now).map { it.text!!.trim() } != r.texts) return null
        val old = before.nodes.firstOrNull { it.id == r.click.nodeId } ?: return null
        val label = labels(old, before)
        val same = now.nodes.filter { it.clickable && it.visibleToUser && it.enabled && it.resourceId == old.resourceId && it.className == old.className && labels(it, now) == label }
        return (same.singleOrNull() ?: same.singleOrNull { it.bounds == old.bounds })?.let { Action.ClickNode(it.id) }
    }

    /** Is the open chat the one the owner means? Null = yes. */
    private fun recipient(title: String, c: Context): Look.Refused? {
        val to = c.to ?: return Look.Refused("no_to", "NOT RUN: add \"to\": the recipient as the owner said it")
        if (to == LoopReply.OPEN_CHAT) return if (c.startedIn != null && c.startedIn == title) null
            else Look.Refused("not_open", "NOT RUN: this chat was not open at the start; whom does the owner mean?", ask = true)
        val key = name(to)
        if (key.isEmpty() || !CommandText.fold(c.ownerWords).contains(key)) return Look.Refused("not_named", "NOT RUN: the owner did not say that name; ask", ask = true)
        val t = name(title)
        if (!t.contains(key)) return Look.Refused("other_chat", "NOT RUN: the open chat is not with that person")
        val exact = t == key
        if (isGroup(title) && !exact) return Look.Refused("group", "NOT RUN: this is a group; ask the owner", ask = true)
        val rivals = c.others.map(::name).filter { it.contains(key) && it != t }.toSet()
        if (rivals.isNotEmpty() && !(c.asked && exact)) return Look.Refused("similar", "NOT RUN: several similar names; ask the owner which one", ask = true)
        return null
    }

    /** The same send on a screen read later (ids may have moved), or null when anything that was said has changed. */
    fun same(r: Look.Ready, before: ScreenSnapshot, now: ScreenSnapshot): Action.ClickNode? {
        if (now.secure || now.packageName != r.packageName) return null
        val f = messageFields(now).singleOrNull() ?: return null
        if (f.text != r.text || title(now, f) != r.recipient) return null
        val old = before.nodes.firstOrNull { it.id == r.click.nodeId } ?: return null
        val label = labels(old, before)
        val same = now.nodes.filter { n ->
            n.clickable && n.visibleToUser && n.enabled && n.resourceId == old.resourceId && n.className == old.className && labels(n, now) == label &&
                isSend(n, now, listOf(f))
        }
        return (same.singleOrNull() ?: same.singleOrNull { it.bounds == old.bounds })?.let { Action.ClickNode(it.id) }
    }

    /** After the press: the text has left the input field. */
    fun left(r: Look.Ready, now: ScreenSnapshot): Boolean = !now.secure && now.packageName == r.packageName && now.nodes.any { it.editable && it.visibleToUser } &&
        messageFields(now).none { it.text == r.text }

    private val ASKS = Regex(
        "送(?:って|る|れ|り|ろ|信)|伝え|返信|返事|返し(?:て|と)|連絡|知らせ|メッセージ|メール(?:して|を)|(?:って|と|に)(?:ライン|LINE)(?:し|を|で)|言って|言っと|投稿|" +
            "\\b(?:send|tell(?! me)|reply|respond|message|text|let (?!me)\\S+ know|write to|post)\\b|发|告诉|回复|通知|转告|跟.+说",
        RegexOption.IGNORE_CASE,
    )
    fun asksToSend(ownerWords: String): Boolean = ASKS.containsMatchIn(CommandText.nfkc(ownerWords))

    // --- reading the screen

    private val SEND_ID = Regex("send|submit|post(?!er|al|code)", RegexOption.IGNORE_CASE)
    private val BARE_SEND = setOf("送信", "送信する", "送る", "投稿", "投稿する", "send", "sendmessage", "post", "tweet", "发送", "发布")
    private const val MAX_BUTTON_LABEL = 20
    private val POINT = Look.Refused("point", "NOT RUN: press the send button with click_node")

    /** A point where nothing is listed. With an empty input field in sight it may be the floating "Paste", which has no node. */
    private fun blind(a: Action, s: ScreenSnapshot) = Unlisted.at(a, s) && (messageFields(s).isNotEmpty() || s.nodes.none { it.editable && it.visibleToUser })

    private val UNLISTED = Look.Refused("unlisted", "NOT RUN: nothing is listed at that point, look again and use click_node")

    private fun isSend(n: UiNode, s: ScreenSnapshot, filled: List<UiNode>): Boolean {
        if (n.editable) return false
        val label = labels(n, s).joinToString(" ")
        // 「送信」 itself is always one, with or without a text that can be read.
        if (CommandText.fold(label) in BARE_SEND) return true
        if (filled.isEmpty()) return false
        // Some buttons say "SMS" or "OK" and only their id says that they send.
        if (sendsById(n)) return true
        if (label.isNotBlank()) return label.length <= MAX_BUTTON_LABEL && RiskWords.send(label) != null
        // Without a label: by its id, or because it sits right of a filled message field.
        return n.resourceId?.substringAfterLast('/')?.let(SEND_ID::containsMatchIn) == true || filled.any { beside(n.bounds.centerX, n.bounds.centerY, it) }
    }

    private val SENDS_ID = Regex("(?:^|[_-])(?:send|submit)(?:$|[_-])|(?:send|submit)_?(?:message|msg|button|btn)", RegexOption.IGNORE_CASE)
    private fun sendsById(n: UiNode) = n.checked == null && !n.editable && n.resourceId?.substringAfterLast('/')?.let(SENDS_ID::containsMatchIn) == true

    /** [n] sends by its id and a text is typed: for [DefaultSafetyPolicy], which otherwise judges words only. */
    fun sendsTyped(n: UiNode, s: ScreenSnapshot): Boolean = sendsById(n) && messageFields(s).isNotEmpty()

    private fun beside(x: Int, y: Int, f: UiNode) = y in (f.bounds.top - f.bounds.height / 2)..(f.bounds.bottom + f.bounds.height / 2) && x >= f.bounds.centerX &&
        !(x < f.bounds.right && y in f.bounds.top..f.bounds.bottom && x < f.bounds.right - f.bounds.width / 4)

    private val SEARCH_FIELD = Regex("url|omnibox|search|query|address|検索|アドレス|搜索|网址", RegexOption.IGNORE_CASE)
    private fun isSearch(n: UiNode?) = n != null &&
        SEARCH_FIELD.containsMatchIn(listOfNotNull(n.resourceId?.substringAfterLast('/'), n.contentDescription, n.hintText).joinToString(" "))

    private fun target(a: Action.TypeText, s: ScreenSnapshot): UiNode? =
        (if (a.nodeId != null) s.nodes.firstOrNull { it.id == a.nodeId } else null) ?: s.nodes.filter { it.editable && it.visibleToUser }.singleOrNull()

    private fun messageFields(s: ScreenSnapshot) =
        s.nodes.filter { it.editable && it.visibleToUser && !it.text.isNullOrBlank() && it.text != it.hintText && !isSearch(it) }

    /** The clickable node that [n] belongs to, else [n] itself. */
    private fun control(n: UiNode, s: ScreenSnapshot): UiNode {
        var cur: UiNode? = n
        var guard = 0
        while (cur != null && guard++ < 64) {
            if (cur.clickable) return cur
            val p = cur.parentId
            cur = s.nodes.firstOrNull { it.id == p }
        }
        return n
    }

    private fun hit(s: ScreenSnapshot, x: Int, y: Int): UiNode? = dev.contralto.core.rules.Covered.hit(s, x, y) { it.clickable }

    /** Texts of a control and of what is inside it, in order. */
    private fun labels(n: UiNode, s: ScreenSnapshot): List<String> {
        val kids = s.nodes.groupBy { it.parentId }
        val out = LinkedHashSet<String>()
        fun walk(x: UiNode, depth: Int) {
            listOf(x.text, x.contentDescription).forEach { t -> t?.trim()?.takeIf { it.isNotEmpty() }?.let(out::add) }
            if (depth < 8) kids[x.id]?.forEach { if (!it.clickable) walk(it, depth + 1) }
        }
        walk(n, 0)
        return out.toList()
    }

    private val TITLE_ID = Regex("title|(?:contact|conversation|chat|header|room|user|display)_?name", RegexOption.IGNORE_CASE)
    private val NOT_TITLE_ID = Regex("sub_?title|status|time|date|message", RegexOption.IGNORE_CASE)

    /**
     * Who the open chat is with: the one title above [field] in its own pane. Two different candidates, or none: null, and
     * nothing is sent. A message on screen is never taken for the title.
     */
    fun title(s: ScreenSnapshot, field: UiNode): String? {
        val byId = s.nodes.associateBy { it.id }
        fun inList(n: UiNode): Boolean {
            var p = byId[n.parentId]
            var guard = 0
            while (p != null && guard++ < 64) { if (p.scrollable) return true; p = byId[p.parentId] }
            return false
        }
        val lists = s.nodes.filter { it.scrollable && it.visibleToUser && overlaps(it, field) && it.bounds.height > s.screenHeight / 5 }.minOfOrNull { it.bounds.top }
        val top = s.nodes.filter { n ->
            n.visibleToUser && !n.editable && !n.text.isNullOrBlank() && overlaps(n, field) && n.bounds.centerY < s.screenHeight / 5 &&
                n.bounds.bottom <= field.bounds.top && (lists == null || n.bounds.centerY <= lists) && !inList(n)
        }
        fun id(n: UiNode) = n.resourceId?.substringAfterLast('/').orEmpty()
        val named = top.filter { TITLE_ID.containsMatchIn(id(it)) && !NOT_TITLE_ID.containsMatchIn(id(it)) }
        return (named.ifEmpty { top }).map { it.text!!.trim() }.distinct().singleOrNull()
    }

    private fun overlaps(n: UiNode, field: UiNode) = n.bounds.right > field.bounds.left && n.bounds.left < field.bounds.right

    /** The chat open on [s], or null: for "reply to this". */
    fun openChat(s: ScreenSnapshot): String? =
        s.nodes.filter { it.editable && it.visibleToUser && !isSearch(it) }.singleOrNull()?.let { title(s, it) }

    private val NOT_A_NAME = Regex("検索|search|搜索", RegexOption.IGNORE_CASE)

    /** The first text of every row of a list screen: in a list of chats or contacts, the names. An open chat has none. */
    fun names(s: ScreenSnapshot): Set<String> {
        if (s.secure || s.nodes.any { it.editable && it.visibleToUser && !isSearch(it) }) return emptySet()
        return s.nodes.filter { it.clickable && it.visibleToUser && !it.editable }.mapNotNull { labels(it, s).firstOrNull() }
            .filter { it.length <= 30 && !NOT_A_NAME.containsMatchIn(it) }.toSet()
    }

    private val COUNT = Regex("\\s*[(（]\\s*\\d+\\s*(?:人|名|members?|people)?\\s*[)）]\\s*$", RegexOption.IGNORE_CASE)
    private val HONORIFIC = Regex("(?:さん|くん|君|ちゃん|様|さま|殿)$")

    fun isGroup(title: String): Boolean = COUNT.containsMatchIn(title) || title.count { it == ',' || it == '、' } >= 1

    private fun name(s: String): String = CommandText.fold(CommandText.nfkc(s).replace(COUNT, "").trim().replace(HONORIFIC, ""))
}
