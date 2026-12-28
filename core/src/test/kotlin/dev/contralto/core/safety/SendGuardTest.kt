package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What may be sent on a model's proposal. All names and texts are invented. */
class SendGuardTest {
    private val send = 5
    private fun chat(title: String?, text: String?, button: String? = null, buttonId: String? = "x:id/send_button", extra: List<UiNode> = emptyList()) =
        ScreenSnapshot("com.example.chat", null, 1000, 2000, listOfNotNull(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
            title?.let { UiNode(1, 0, text = it, resourceId = "x:id/header_title", bounds = Bounds(150, 60, 700, 140)) },
            UiNode(2, 0, scrollable = true, bounds = Bounds(0, 160, 1000, 1800)),
            UiNode(3, 2, text = "あした何時？", bounds = Bounds(40, 180, 600, 260)),
            UiNode(4, 0, text = text ?: "メッセージを入力", hintText = "メッセージを入力", editable = true, bounds = Bounds(150, 1850, 850, 1950)),
            UiNode(send, 0, contentDescription = button, resourceId = buttonId, className = "ImageView", clickable = true, bounds = Bounds(870, 1850, 980, 1950)),
        ) + extra)

    private fun ctx(words: String = "田中さんに10分遅れると伝えて", to: String? = "田中さん", others: Set<String> = emptySet(), started: String? = null, asked: Boolean = false) =
        SendGuard.Context(words, to, started, others, asked)
    private fun look(s: ScreenSnapshot, c: SendGuard.Context = ctx(), a: Action = Action.ClickNode(send)) = SendGuard.look(a, s, c)
    private fun refused(code: String, l: SendGuard.Look) = assertEquals(code, (l as? SendGuard.Look.Refused)?.code, l.toString())

    @Test fun recipientAndTextComeFromTheScreen() {
        for (s in listOf(chat("田中 太郎", "10分遅れます"), chat("田中 太郎", "10分遅れます", "送信", null), chat("田中 太郎", "10分遅れます", null, null))) {
            val r = assertIs<SendGuard.Look.Ready>(look(s))
            assertEquals("田中 太郎", r.recipient); assertEquals("10分遅れます", r.text); assertFalse(r.group)
        }
        // A tap on the button is the same send; one beside it is not guessed at.
        assertIs<SendGuard.Look.Ready>(look(chat("田中 太郎", "10分遅れます"), a = Action.Tap(900, 1900)))
        refused("point", look(chat("田中 太郎", "10分遅れます").let { s -> s.copy(nodes = s.nodes.filter { it.id != send }) }, a = Action.Tap(900, 1900)))
        refused("point", look(chat("田中 太郎", "10分遅れます"), a = Action.LongPress(900, 1900)))
        refused("enter", look(chat("田中 太郎", null), a = Action.TypeText(4, "10分遅れます", submit = true)))
    }

    /** Seen on 2026-12-23: a button that says "SMS" / "OK", only its id says send. It was pressed without asking. */
    @Test fun aSendButtonWithAnotherLabelIsStillASend() {
        for (label in listOf("SMS", "OK", "MMS")) {
            val s = chat("田中 太郎", "10分遅れます", label, "x:id/thread_send_message")
            assertIs<SendGuard.Look.Ready>(look(s), label)
            refused("not_asked", look(s, ctx("田中さんとのチャットを開いて")))
            // The brains without the richer contract have only the policy.
            assertIs<dev.contralto.core.Verdict.Confirm>(DefaultSafetyPolicy().check(Action.ClickNode(send), s), label)
        }
        val other = chat("田中 太郎", "10分遅れます", "絵文字", "x:id/emoji")
        assertEquals(SendGuard.Look.No, look(other))
        assertEquals(dev.contralto.core.Verdict.Allow, DefaultSafetyPolicy().check(Action.ClickNode(send), other))
        // Nothing typed: nothing can be sent.
        assertEquals(SendGuard.Look.No, look(chat("田中 太郎", null, "SMS", "x:id/thread_send_message")))
    }

    /** Seen on 2026-12-28: the list came without the input field and the send button, a point was tapped, and the text was sent. */
    @Test fun aPointWithNothingListedIsNotTappedWhenSendingWasAsked() {
        val whole = chat("田中 太郎", "10分遅れます", "SMS", "x:id/thread_send_message")
        val part = whole.copy(nodes = whole.nodes.filter { it.id != send && it.id != 4 })
        refused("unlisted", look(part, a = Action.Tap(900, 1900)))
        refused("unlisted", look(part, a = Action.LongPress(900, 1900)))
        // A clickable page behind it says nothing about what is there.
        refused("unlisted", look(part.copy(nodes = part.nodes.map { if (it.id == 0) it.copy(clickable = true) else it }), a = Action.Tap(900, 1900)))
        // An empty field in sight: the floating "Paste" has no node. Once something is typed, no more.
        assertEquals(SendGuard.Look.No, look(chat("田中 太郎", null), a = Action.Tap(300, 1700)))
        refused("unlisted", look(chat("田中 太郎", "10分遅れます"), a = Action.Tap(300, 1700)))
        // Something that is listed there and is no send button; and a command that asks for no sending.
        assertEquals(SendGuard.Look.No, look(part, a = Action.Tap(100, 200)))
        assertEquals(SendGuard.Look.No, look(part, ctx("この絵に丸を描いて"), Action.Tap(900, 1900)))
    }

    @Test fun otherControlsAreNoSend() {
        assertEquals(SendGuard.Look.No, look(chat("田中 太郎", null, null, "x:id/mic"))) // nothing typed yet
        assertEquals(SendGuard.Look.No, look(chat("田中 太郎", "10分"), a = Action.ClickNode(3)))
        assertEquals(SendGuard.Look.No, look(chat("田中 太郎", "10分"), a = Action.Back))
        assertEquals(SendGuard.Look.No, look(chat("田中 太郎", "x"), a = Action.TypeText(4, "10分遅れます")))
    }

    @Test fun theWrongChatIsNeverSentTo() {
        refused("other_chat", look(chat("山田 花子", "10分遅れます")))
        refused("not_named", look(chat("山田 花子", "10分遅れます"), ctx(to = "山田")))
        refused("no_to", look(chat("田中 太郎", "10分遅れます"), ctx(to = null)))
        refused("title", look(chat(null, "10分遅れます")))
        refused("title", look(chat("田中 太郎", "10分遅れます", extra = listOf(UiNode(9, 0, text = "田中 花子", resourceId = "x:id/user_name", bounds = Bounds(150, 60, 700, 140))))))
    }

    @Test fun similarNamesAndGroupsAreAsked() {
        refused("similar", look(chat("田中 太郎", "10分遅れます"), ctx(others = setOf("田中 太郎", "田中 花子", "山田"))))
        // The owner's answer names one.
        val answered = ctx(words = "田中さんに10分遅れると伝えて\n田中太郎", to = "田中太郎", others = setOf("田中 太郎", "田中 花子"), asked = true)
        assertIs<SendGuard.Look.Ready>(look(chat("田中 太郎", "10分遅れます"), answered))
        refused("other_chat", look(chat("田中 花子", "10分遅れます"), answered))
        refused("group", look(chat("田中会 (12)", "10分遅れます")))
        assertTrue(assertIs<SendGuard.Look.Ready>(look(chat("家族 (4)", "10分遅れます"), ctx("家族に10分遅れると伝えて", "家族"))).group)
    }

    @Test fun nothingIsSentThatTheOwnerDidNotAskFor() {
        refused("not_asked", look(chat("田中 太郎", "10分遅れます"), ctx("田中さんの最後のトークを読んで")))
        refused("not_asked", look(chat("田中 太郎", "10分遅れます"), ctx("田中さんに返事を書いて、送信はしないで")))
        assertFalse(SendGuard.asksToSend("look up the weather and tell me"))
        assertFalse(SendGuard.asksToSend("明日の天気を調べて教えて"))
        assertTrue(SendGuard.asksToSend("tell Ken that I am late"))
    }

    private fun page(url: String?, button: String = "Submit", pkg: String = "com.android.chrome", text: String = "20250") = ScreenSnapshot(pkg, null, 1000, 2000, listOfNotNull(
        url?.let { UiNode(1, -1, text = it, resourceId = "com.android.chrome:id/url_bar", editable = true, clickable = true, bounds = Bounds(150, 60, 700, 140)) },
        UiNode(2, -1, text = text, hintText = "Enter the product", editable = true, bounds = Bounds(100, 300, 600, 380)),
        UiNode(send, -1, text = button, clickable = true, bounds = Bounds(620, 300, 800, 380))))

    @Test fun aWebFormTheOwnerAskedToFillIsAskedAbout() {
        val file = "content://com.android.providers.downloads.documents/document/raw%3A%2Fstorage%2Femulated%2F0%2FDownload%2Ftask.html"
        val fill = ctx("click the button 5 times and enter their product in the form", to = null)
        val r = assertIs<SendGuard.Look.Form>(look(page(file), fill)); assertEquals(listOf("20250"), r.texts)
        assertIs<SendGuard.Look.Form>(look(page("example.com/contact", "送信"), ctx("問い合わせフォームに入力して送信して", to = null)))
        assertEquals(Action.ClickNode(send), SendGuard.same(r, page(file), page(file)))
        assertNull(SendGuard.same(r, page(file), page(file, text = "7"))); assertNull(SendGuard.same(r, page(file), page("example.com")))
        // Everything else stays as it was: another wish, "don't submit", an app, a mail or chat site, a recipient, another button.
        refused("not_asked", look(page(file), ctx("ページを読んで", to = null)))
        refused("not_asked", look(page(file), ctx("フォームに入力して、送信はしないで", to = null)))
        refused("not_asked", look(page(file, pkg = "com.example.chat"), fill))
        for (u in listOf("mail.google.com/mail", "www.messenger.com/t/1", "example.com/inbox")) refused("not_asked", look(page(u), fill))
        refused("not_asked", look(page(file), ctx("enter it in the form", to = "Ken")))
        refused("not_asked", look(page(file, "Post"), fill))
        refused("no_address", look(page(null), fill))
        for (w in listOf("プラットフォームの名前を入力して", "enter the information", "フォームを開いて")) assertFalse(SendGuard.asksToFillForm(w), w)
    }

    @Test fun replyToTheOpenChat() {
        val words = "わかったって返信して"
        assertIs<SendGuard.Look.Ready>(look(chat("山田 花子", "わかった"), ctx(words, "open_chat", started = "山田 花子")))
        refused("not_open", look(chat("山田 花子", "わかった"), ctx(words, "open_chat", started = "田中 太郎")))
        refused("not_open", look(chat("山田 花子", "わかった"), ctx(words, "open_chat")))
        assertEquals("山田 花子", SendGuard.openChat(chat("山田 花子", null)))
    }

    @Test fun rightBeforeSendingEverythingIsReadAgain() {
        val s = chat("田中 太郎", "10分遅れます")
        val r = assertIs<SendGuard.Look.Ready>(look(s))
        assertEquals(Action.ClickNode(send), SendGuard.same(r, s, s))
        // Ids move when a message comes in.
        val moved = s.copy(nodes = s.nodes.map { n -> n.copy(id = n.id + 10, parentId = if (n.parentId < 0) -1 else n.parentId + 10) })
        assertEquals(Action.ClickNode(send + 10), SendGuard.same(r, s, moved))
        assertNull(SendGuard.same(r, s, chat("田中 太郎", "20分遅れます")))
        assertNull(SendGuard.same(r, s, chat("田中 花子", "10分遅れます")))
        assertNull(SendGuard.same(r, s, s.copy(packageName = "com.example.other")))
        assertNull(SendGuard.same(r, s, s.copy(secure = true)))
        assertTrue(SendGuard.left(r, chat("田中 太郎", null)))
        assertFalse(SendGuard.left(r, s))
    }

    @Test fun namesComeFromListsOnly() {
        val list = ScreenSnapshot("com.example.chat", null, 1000, 2000, listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, clickable = true, bounds = Bounds(0, 200, 1000, 300)), UiNode(2, 1, text = "田中 太郎", bounds = Bounds(0, 200, 500, 250)),
            UiNode(3, 1, text = "田中です、よろしく", bounds = Bounds(0, 250, 500, 300)),
            UiNode(4, 0, text = "「田中」を検索", clickable = true, bounds = Bounds(0, 300, 1000, 400)),
        ))
        assertEquals(setOf("田中 太郎"), SendGuard.names(list))
        assertEquals(emptySet(), SendGuard.names(chat("田中 太郎", "x")))
    }
}
