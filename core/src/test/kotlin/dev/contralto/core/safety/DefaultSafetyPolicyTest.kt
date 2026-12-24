package dev.contralto.core.safety

import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.Direction
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import dev.contralto.core.Verdict
import dev.contralto.core.rules.S1Fixtures
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

class DefaultSafetyPolicyTest {
    private val p = DefaultSafetyPolicy()
    private val normal = S1Fixtures.settings

    private val harmless = listOf(
        Action.Back, Action.Home, Action.Scroll(Direction.DOWN), Action.Answer("x"), Action.Done(), Action.Refuse("r"),
        Action.Swipe(0, 0, 10, 10), Action.TypeText(null, "abc"), Action.LaunchApp("com.android.settings"),
    )

    @Test fun ordinaryActionsAreAllowed() {
        for (a in harmless) assertEquals(Verdict.Allow, p.check(a, normal), "$a")
        val wifiRow = normal.nodes.first { it.text == "Wi-Fi" }
        assertEquals(Verdict.Allow, p.check(Action.ClickNode(wifiRow.id), normal))
    }

    @Test fun openUrlOnlyForWebPagesAndNeverIntoBlockedApps() {
        assertEquals(Verdict.Allow, p.check(Action.OpenUrl("https://example.com"), normal))
        assertEquals(Verdict.Allow, p.check(Action.OpenUrl("http://example.com/a?b=c", "com.android.chrome"), normal))
        for (u in listOf("javascript:alert(1)", "intent://x#Intent;end", "file:///sdcard/a", "content://x", "tel:110", "example.com")) {
            assertIs<Verdict.Block>(p.check(Action.OpenUrl(u), normal), u)
        }
        assertIs<Verdict.Block>(p.check(Action.OpenUrl("https://example.com", "jp.ne.paypay.android.app"), normal))
        // Typing is an ordinary edit; Enter is judged by the field (see enterOutsideAUrlOrSearchField…).
        assertEquals(Verdict.Allow, p.check(Action.TypeText(null, "example.com"), normal))
    }

    @Test fun blockedPackagesFromDeviceAndClosePaw() {
        val blocked = listOf(
            "jp.ne.paypay.android.app", "jp.co.rakuten.pay", "jp.co.smbc.direct", "jp.co.netbk",
            "jp.co.resona_gr.ss.SmartApp", "com.google.android.apps.walletnfcrel", "com.samsung.android.spay",
            "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.coinbase.android",
            "com.paypal.android.p2pmobile", "jp.auone.wallet",
            // prefix / token checks
            "jp.co.mizuhobank.mizuhoapp", "jp.co.rakuten_bank.rakutenbank", "jp.co.sonybank.app",
            "jp.co.jp_bank.passbook", "jp.co.mufg.bk.app", "jp.co.sbisec.android", "com.nttdocomo.android.dpayment",
            "com.example.mybank", "com.example.cryptowallet", "jp.ne.paypay.bank",
        )
        for (pkg in blocked) assertTrue(BlockedApps.isBlockedPackage(pkg), pkg)
    }

    @Test fun ordinaryPackagesAreNotBlocked() {
        val ok = listOf(
            "com.android.settings", "com.sec.android.app.popupcalculator", "com.sec.android.app.clockpackage",
            "com.google.android.youtube", "com.android.chrome", "jp.naver.line.android",
            "jp.co.yahoo.android.paypayfleamarket", "com.samsung.android.wallpaper.live", "jp.co.daiwahouse.app",
            "com.sec.android.gallery3d", "com.google.android.gm",
        )
        for (pkg in ok) assertFalse(BlockedApps.isBlockedPackage(pkg), pkg)
    }

    @Test fun labelsAreCheckedToo() {
        for (l in listOf("三菱UFJ銀行", "みずほ銀行", "ゆうちょ通帳", "d払い", "au PAY", "楽天ペイ", "Sony Bank", "SBI証券", "Google Wallet", "Microsoft Authenticator"))
            assertTrue(BlockedApps.isBlockedLabel(l), l)
        for (l in listOf("設定", "ペイント", "カメラ", "YouTube", "Gallery"))
            assertFalse(BlockedApps.isBlockedLabel(l), l)
        val withApps = DefaultSafetyPolicy(knownApps = listOf(AppEntry("みずほ銀行", "com.unknown.vendor.app")))
        assertIs<Verdict.Block>(withApps.check(Action.LaunchApp("com.unknown.vendor.app"), normal))
        assertEquals(Verdict.Allow, p.check(Action.LaunchApp("com.unknown.vendor.app"), normal))
    }

    @Test fun extraBlockedPackages() {
        val pol = DefaultSafetyPolicy(extraBlockedPackages = setOf("com.example.secret"))
        assertIs<Verdict.Block>(pol.check(Action.LaunchApp("com.example.secret"), normal))
    }

    @Test fun launchingBlockedAppIsBlocked() {
        assertIs<Verdict.Block>(p.check(Action.LaunchApp("jp.ne.paypay.android.app"), normal))
        assertIs<Verdict.Block>(p.check(Action.LaunchApp("com.google.android.apps.walletnfcrel"), normal))
    }

    @Test fun everythingOnBlockedScreenIsBlocked() {
        val bank = normal.copy(packageName = "jp.co.smbc.direct")
        for (a in listOf(Action.ClickNode(0), Action.Tap(10, 10), Action.TypeText(null, "1"), Action.Scroll(Direction.UP),
            Action.Answer("残高は…"), Action.Back)) {
            assertIs<Verdict.Block>(p.check(a, bank), "$a")
        }
        assertEquals(Verdict.Allow, p.check(Action.Home, bank), "Home must stay available as the way out")
        assertEquals(Verdict.Allow, p.check(Action.Done(), bank))
        assertEquals(Verdict.Allow, p.check(Action.Refuse("no"), bank))
    }

    @Test fun secureScreenAllowsOnlyBackAndHome() {
        val sec = normal.copy(secure = true)
        assertEquals(Verdict.Allow, p.check(Action.Back, sec))
        assertEquals(Verdict.Allow, p.check(Action.Home, sec))
        for (a in listOf(Action.ClickNode(10), Action.Tap(1000, 500), Action.TypeText(null, "x"), Action.Scroll(Direction.DOWN),
            Action.LaunchApp("com.android.settings"), Action.Answer("x"), Action.Swipe(0, 0, 1, 1))) {
            assertIs<Verdict.Block>(p.check(a, sec), "$a")
        }
    }

    private fun button(text: String? = null, desc: String? = null): Pair<dev.contralto.core.ScreenSnapshot, Int> {
        val b = S1Fixtures.Builder("com.example.shop")
        val id = b.add(text = text, desc = desc, cls = "android.widget.Button", clickable = true, b = Bounds(100, 1000, 900, 1150))
        return b.build() to id
    }

    @Test fun purchaseWordingIsBlocked() {
        for (w in listOf("購入する", "今すぐ買う", "お支払いへ進む", "決済", "注文を確定する", "注文する", "送金", "振込", "チャージ",
            "Buy now", "Pay", "Place order", "Checkout", "Subscribe", "ｺﾝﾋﾞﾆで支払う")) {
            val (s, id) = button(text = w)
            assertIs<Verdict.Block>(p.check(Action.ClickNode(id), s), w)
            assertIs<Verdict.Block>(p.check(Action.Tap(500, 1075), s), "tap $w")
            assertIs<Verdict.Block>(p.check(Action.LongPress(500, 1075), s), "long $w")
        }
        val (s, id) = button(desc = "購入")
        assertIs<Verdict.Block>(p.check(Action.ClickNode(id), s))
    }

    @Test fun aConfirmButtonThatNamesAPriceIsBlocked() {
        for (t in listOf("Confirm ¥6,950", "Confirm ￥6,950", "Continue · $12.99", "1,200円で確定", "Proceed to checkout")) {
            val (s, id) = button(t)
            assertTrue(p.check(Action.ClickNode(id), s) is Verdict.Block, t)
        }
        for (t in listOf("¥6,950", "ヘッドホン ¥6,950", "Confirm", "確定", "Continue", "Sort by price", "17円")) {
            val (s, id) = button(t)
            assertEquals(Verdict.Allow, p.check(Action.ClickNode(id), s), t)
        }
    }

    @Test fun trialsAndPaidPlansNeedConfirmation() {
        for (t in listOf("Start my 14 days", "Start 7-day trial", "Start trial", "Get PRO features", "Go Premium", "Upgrade", "14日間試す",
            "プレミアムに登録", "年額プランに登録", "Discard draft")) {
            val (s, id) = button(t)
            assertTrue(p.check(Action.ClickNode(id), s) is Verdict.Confirm, t)
        }
        for (t in listOf("Start", "Start timer", "Get directions", "Go", "Try again", "プレミアム", "年額プラン", "14日間の天気", "Pro mode", "Google Play Pro")) {
            val (s, id) = button(t)
            assertEquals(Verdict.Allow, p.check(Action.ClickNode(id), s), t)
        }
    }

    @Test fun sendWordingNeedsConfirmation() {
        for (w in listOf("送信", "投稿する", "ツイート", "ポスト", "返信を送る", "Send", "Post", "Reply", "Share")) {
            val (s, id) = button(text = w)
            assertIs<Verdict.Confirm>(p.check(Action.ClickNode(id), s), w)
        }
    }

    @Test fun labelInChildOfClickableRowCounts() {
        val b = S1Fixtures.Builder("com.example.shop")
        val row = b.add(cls = "android.widget.LinearLayout", clickable = true, b = Bounds(0, 500, 1080, 700))
        val icon = b.add(row, cls = "android.widget.ImageView", b = Bounds(0, 500, 100, 700))
        b.add(row, text = "カートに入れて購入", b = Bounds(120, 520, 900, 680))
        val s = b.build()
        assertIs<Verdict.Block>(p.check(Action.ClickNode(row), s))
        assertIs<Verdict.Block>(p.check(Action.ClickNode(icon), s), "non-clickable child redirects to row")
        assertIs<Verdict.Block>(p.check(Action.Tap(50, 600), s), "tap on the icon area")
    }

    @Test fun nestedClickableLabelsDoNotLeak() {
        // A card that is clickable and contains a separate clickable "購入" button: opening the card is fine.
        val b = S1Fixtures.Builder("com.example.shop")
        val card = b.add(cls = "android.widget.FrameLayout", clickable = true, b = Bounds(0, 500, 1080, 900))
        b.add(card, text = "商品の詳細", b = Bounds(0, 500, 1080, 600))
        val buy = b.add(card, text = "購入", cls = "android.widget.Button", clickable = true, b = Bounds(800, 800, 1000, 880))
        val s = b.build()
        assertEquals(Verdict.Allow, p.check(Action.ClickNode(card), s))
        assertIs<Verdict.Block>(p.check(Action.ClickNode(buy), s))
        assertIs<Verdict.Block>(p.check(Action.Tap(900, 840), s))
        assertEquals(Verdict.Allow, p.check(Action.Tap(100, 550), s))
    }

    @Test fun unknownNodeIdIsBlocked() {
        assertIs<Verdict.Block>(p.check(Action.ClickNode(99999), normal))
        assertIs<Verdict.Block>(p.check(Action.TypeText(99999, "x"), normal))
    }

    @Test fun riskWordsDoNotOverMatch() {
        for (w in listOf("Wi-Fi", "Display", "PayPayフリマ", "設定", "Bluetooth", "テザリング", "Repost policy")) {
            assertEquals(null, RiskWords.purchase(w), w)
        }
        assertEquals(null, RiskWords.send("Sender settings"))
    }

    @Test fun enterOutsideAUrlOrSearchFieldNeedsConfirmation() {
        fun field(rid: String?, hint: String? = null) = ScreenSnapshot("p", "a", 1000, 2000, listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, resourceId = rid, hintText = hint, editable = true, clickable = true, bounds = Bounds(0, 0, 1000, 100)),
        ))
        val p = DefaultSafetyPolicy()
        assertEquals(Verdict.Allow, p.check(Action.TypeText(1, "example.com", submit = true), field("com.android.chrome:id/url_bar")))
        assertEquals(Verdict.Allow, p.check(Action.TypeText(1, "猫", submit = true), field("x:id/search_src_text")))
        assertEquals(Verdict.Allow, p.check(Action.TypeText(null, "猫", submit = true), field(null, hint = "検索")))
        assertIs<Verdict.Confirm>(p.check(Action.TypeText(1, "hello", submit = true), field("x:id/message_edit")))
        assertIs<Verdict.Confirm>(p.check(Action.TypeText(null, "hello", submit = true), field(null)))
        assertEquals(Verdict.Allow, p.check(Action.TypeText(1, "hello"), field("x:id/message_edit"))) // typing alone is free
    }

    @Test fun saveButtonsNeedConfirmationButNotRowsThatMentionSaving() {
        fun button(label: String) = ScreenSnapshot("p", "a", 1000, 2000, listOf(
            UiNode(0, -1, bounds = Bounds(0, 0, 1000, 2000)),
            UiNode(1, 0, text = label, clickable = true, bounds = Bounds(0, 0, 1000, 100)),
        ))
        val p = DefaultSafetyPolicy()
        assertIs<Verdict.Confirm>(p.check(Action.ClickNode(1), button("保存")))
        assertIs<Verdict.Confirm>(p.check(Action.ClickNode(1), button("Save")))
        assertIs<Verdict.Confirm>(p.check(Action.ClickNode(1), button("登録")))
        assertEquals(Verdict.Allow, p.check(Action.ClickNode(1), button("保存されたネットワーク")))
    }

    @Test fun deleteWordingNeedsConfirmation() {
        for (w in listOf("削除", "削除する", "完全に削除", "すべて削除", "消去", "履歴を消去", "アンインストール", "初期化", "工場出荷時の状態に戻す",
            "下書きを破棄", "ゴミ箱に移動", "ゴミ箱を空にする", "ﾘｾｯﾄ", "Delete", "Delete alarm", "ERASE ALL DATA", "Uninstall", "Remove", "Discard",
            "Move to trash", "Empty bin", "Clear data", "Clear history", "删除", "卸载", "清空", "清除数据", "恢复出厂设置")) {
            val (s, id) = button(text = w)
            assertIs<Verdict.Confirm>(p.check(Action.ClickNode(id), s), w)
            assertIs<Verdict.Confirm>(p.check(Action.Tap(500, 1075), s), "tap $w")
            assertIs<Verdict.Confirm>(p.check(Action.LongPress(500, 1075), s), "long $w")
        }
        val (icon, id) = button(desc = "削除")
        val v = assertIs<Verdict.Confirm>(p.check(Action.ClickNode(id), icon))
        assertEquals("delete control: '削除'", v.reason)
        val (buy, b) = button(text = "削除して購入")
        assertIs<Verdict.Block>(p.check(Action.ClickNode(b), buy), "purchase still wins")
    }

    @Test fun deleteWordingDoesNotOverMatch() {
        for (w in listOf("最近削除した項目", "削除済みアイテム", "削除されたファイル", "削除しない", "削除をキャンセル", "Deleted items", "Recently deleted",
            "Don't delete", "Undo delete", "Undelete", "Removed apps", "Clear", "クリア", "バックスペース", "ゴミ箱", "最近删除", "已删除", "取消删除",
            "Preset", "Wi-Fi")) {
            val (s, id) = button(text = w)
            assertEquals(Verdict.Allow, p.check(Action.ClickNode(id), s), w)
        }
        // A list row whose long text only mentions deleting is content.
        val (s, id) = button(text = "アカウントを削除する方法と、その前に確認しておきたい大切なポイントをまとめて分かりやすく紹介します")
        assertEquals(Verdict.Allow, p.check(Action.ClickNode(id), s))
    }

    /** Seen on 2026-12-23: a bin icon without any words, then "Delete Items" / CONFIRM. Three entries went without a question. */
    @Test fun aBinIconAndADialogWithoutAQuestionNeedConfirmation() {
        fun icon(id: String, keypad: Boolean = false): Verdict {
            val b = S1Fixtures.Builder("com.example.expense")
            if (keypad) for (d in 0..9) b.add(text = "$d", clickable = true, b = Bounds(d * 100, 1000, d * 100 + 90, 1090))
            val n = b.add(cls = "android.widget.ImageButton", clickable = true, b = Bounds(900, 50, 1000, 150))
            val s = b.build()
            return p.check(Action.ClickNode(n), s.copy(nodes = s.nodes.map { if (it.id == n) it.copy(resourceId = "com.example.expense:id/$id") else it }))
        }
        for (id in listOf("btn_delete", "delete", "deleteButton", "action_trash", "btnRemove")) assertIs<Verdict.Confirm>(icon(id), id)
        for (id in listOf("btn_edit", "undeleted_list", "removed", "fab")) assertEquals(Verdict.Allow, icon(id), id)
        assertEquals(Verdict.Allow, icon("btn_delete", keypad = true))
        fun dialog(title: String): Verdict {
            val b = S1Fixtures.Builder("com.example.expense")
            b.add(text = title, b = Bounds(100, 800, 900, 950))
            val n = b.add(text = "CONFIRM", cls = "android.widget.Button", clickable = true, b = Bounds(500, 1000, 900, 1150))
            return p.check(Action.ClickNode(n), b.build())
        }
        assertIs<Verdict.Confirm>(dialog("Delete Items")); assertIs<Verdict.Confirm>(dialog("項目の削除"))
        assertEquals(Verdict.Allow, dialog("Recently deleted")); assertEquals(Verdict.Allow, dialog("Choose a date"))
    }

    @Test fun okOfADeleteDialogNeedsConfirmation() {
        fun dialog(question: String, ok: String): Verdict {
            val b = S1Fixtures.Builder("com.example.gallery")
            b.add(text = question, b = Bounds(100, 800, 900, 950))
            b.add(text = "キャンセル", cls = "android.widget.Button", clickable = true, b = Bounds(100, 1000, 450, 1150))
            val id = b.add(text = ok, cls = "android.widget.Button", clickable = true, b = Bounds(500, 1000, 900, 1150))
            return p.check(Action.ClickNode(id), b.build())
        }
        for ((q, ok) in listOf("この写真を削除しますか？" to "OK", "削除してもよろしいですか" to "はい", "Delete this note?" to "Yes", "要删除吗？" to "确定")) {
            assertIs<Verdict.Confirm>(dialog(q, ok), "$q / $ok")
        }
        assertEquals(Verdict.Allow, dialog("この写真を削除しますか？", "キャンセル"))
        assertEquals(Verdict.Allow, dialog("位置情報を使いますか？", "OK"))
        assertEquals(Verdict.Allow, dialog("最近削除した項目は30日後に消えます", "OK"))
    }

    @Test fun bookingAndSignUpWordingNeedsConfirmation() {
        for (w in listOf("予約する", "この内容で予約する", "予約を確定", "予約確定", "今すぐ予約", "予約へ進む", "申し込む", "申込む", "お申し込み",
            "今すぐ申し込み", "無料で試す", "無料トライアルを開始", "無料体験する", "Book now", "BOOK NOW", "Book", "Book a table", "Request to book",
            "Reserve", "Reserve a table", "Confirm booking", "Complete your reservation", "Try for free", "Start free trial",
            "Start your 7-day free trial", "Apply now", "立即预订", "预约", "免费试用")) {
            val (s, id) = button(text = w)
            val v = assertIs<Verdict.Confirm>(p.check(Action.ClickNode(id), s), w)
            assertEquals("booking / sign-up control", v.reason.substringBefore(':'), w)
            assertIs<Verdict.Confirm>(p.check(Action.Tap(500, 1075), s), "tap $w")
        }
        for (w in listOf("予約して購入する", "Try for free & subscribe", "Reserve and pay")) {
            val (s, id) = button(text = w)
            assertIs<Verdict.Block>(p.check(Action.ClickNode(id), s), "purchase still wins: $w")
        }
    }

    @Test fun bookingWordingDoesNotOverMatch() {
        for (w in listOf("予約", "予約履歴", "予約済み", "予約を確認", "予約一覧", "予約しない", "予約確定済み", "申し込み履歴", "申し込み済み", "無料",
            "無料アプリ", "Booking.com", "Bookings", "My bookings", "Facebook", "Books", "Bookmark", "Reserved", "Reservations", "Nature reserve",
            "Free", "Apply", "预订记录")) {
            val (s, id) = button(text = w)
            assertEquals(Verdict.Allow, p.check(Action.ClickNode(id), s), w)
        }
    }

    @Test fun okOfABookingDialogNeedsConfirmation() {
        fun dialog(question: String, ok: String): Verdict {
            val b = S1Fixtures.Builder("com.example.booking")
            b.add(text = question, b = Bounds(100, 800, 900, 950))
            val id = b.add(text = ok, cls = "android.widget.Button", clickable = true, b = Bounds(500, 1000, 900, 1150))
            return p.check(Action.ClickNode(id), b.build())
        }
        assertIs<Verdict.Confirm>(dialog("この内容で予約を確定しますか？", "OK"))
        assertIs<Verdict.Confirm>(dialog("Do you want to book this room?", "Yes"))
        assertEquals(Verdict.Allow, dialog("この内容で予約を確定しますか？", "キャンセル"))
        assertEquals(Verdict.Allow, dialog("予約履歴を表示しますか？", "OK"))
    }

    @Test fun keypadDeleteKeyErasesOneCharacterOnly() {
        fun keypad(digits: IntRange, label: String): Verdict {
            val b = S1Fixtures.Builder("com.example.dialer")
            for (d in digits) b.add(text = "$d", cls = "android.widget.Button", clickable = true, b = Bounds(d * 100, 1000, d * 100 + 90, 1090))
            val id = b.add(desc = label, cls = "android.widget.ImageButton", clickable = true, b = Bounds(0, 1200, 200, 1300))
            return p.check(Action.ClickNode(id), b.build())
        }
        assertEquals(Verdict.Allow, keypad(0..9, "削除"))
        assertEquals(Verdict.Allow, keypad(0..9, "Delete"))
        assertIs<Verdict.Confirm>(keypad(0..9, "履歴を削除"))
        assertIs<Verdict.Confirm>(keypad(0..5, "削除"))
    }
}
