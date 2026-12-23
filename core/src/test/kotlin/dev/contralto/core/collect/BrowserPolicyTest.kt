package dev.contralto.core.collect

import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BrowserPolicyTest {
    private fun n(id: Int, text: String? = null, rid: String? = null, top: Int = 1000, editable: Boolean = false,
                  desc: String? = null, hint: String? = null) =
        UiNode(id, if (id == 0) -1 else 0, text = text, contentDescription = desc, hintText = hint, resourceId = rid,
            className = "android.widget.TextView", bounds = Bounds(0, top, 1000, top + 80), editable = editable, clickable = editable)

    private fun page(pkg: String, url: String?, rid: String? = "$pkg:id/url_bar", vararg more: UiNode, activity: String? = null) =
        ScreenSnapshot(pkg, activity, 1000, 2000, listOf(n(0, top = 0), n(1, url, rid, top = 40, editable = true)) + more)

    @Test fun chromeAllowedSiteIsRecorded() {
        val s = page("com.android.chrome", "ja.wikipedia.org/wiki/Android", "com.android.chrome:id/url_bar", n(2, "Android - Wikipedia"))
        assertNull(BrowserPolicy.skipReason(s))
        assertEquals(1, BrowserPolicy.urlNode(s)?.id)
    }

    @Test fun deniedSitesAreSkipped() {
        val denied = listOf(
            "mail.google.com/mail/u/0", "https://www.gmail.com", "outlook.live.com/mail/", "mail.yahoo.co.jp",
            "www.smbc.co.jp/kojin", "direct.bk.mufg.jp", "www.mizuhobank.co.jp", "www.jp-bank.japanpost.jp",
            "www.example-ginko.jp", "paypay.ne.jp", "www.paypal.com/signin", "pay.google.com", "wallet.example.com",
            "www.saisoncard.co.jp", "www.sbisec.co.jp/ETGate", "www.rakuten-sec.co.jp", "www.example-shoken.jp",
            "www.rakuten.co.jp", "x.com/home", "https://twitter.com", "m.facebook.com", "www.instagram.com/p/x",
            "www.threads.net", "www.tiktok.com/@a", "line.me/R/ti/p/x", "discord.com/channels/1", "app.slack.com/client",
            "www.messenger.com", "web.whatsapp.com", "web.telegram.org", "www.linkedin.com/feed", "note.com/foo",
            "accounts.google.com/v3/signin", "myaccount.google.com", "www.amazon.co.jp/gp/buy/spc/handlers/display.html",
            "www.amazon.co.jp/ap/signin?openid=x", "shop.example.com/checkout", "shop.example.com/cart",
            "www.example.com/login", "www.example.com/users/sign-in", "auth.example.com", "www.example.com/oauth2/authorize",
            "coincheck.com", "t.me/somebody",
        )
        for (u in denied) {
            assertTrue(BrowserPolicy.deniedUrl(u), u)
            assertEquals("denied-url", BrowserPolicy.skipReason(page("com.android.chrome", u)), u)
        }
        val ok = listOf("ja.wikipedia.org/wiki/Android", "www.google.com/search?q=weather", "www.youtube.com/watch?v=1",
            "www.amazon.co.jp/dp/B000", "news.yahoo.co.jp/articles/1", "tenki.jp", "https://developer.android.com/guide")
        for (u in ok) assertFalse(BrowserPolicy.deniedUrl(u), u)
    }

    @Test fun unreadableUrlFailsClosed() {
        assertEquals("no-url", BrowserPolicy.skipReason(page("com.android.chrome", null)))
        assertEquals("no-url", BrowserPolicy.skipReason(page("com.android.chrome", "Search or type web address")))
        assertEquals("no-url", BrowserPolicy.skipReason(page("org.mozilla.firefox", "chrome://newtab", rid = null)))
        assertTrue(BrowserPolicy.deniedUrl("not a url"))
    }

    @Test fun otherBrowsersAndGenericAddressBars() {
        assertNull(BrowserPolicy.skipReason(page("com.sec.android.app.sbrowser", "tenki.jp", "com.sec.android.app.sbrowser:id/location_bar_edit_text")))
        assertNull(BrowserPolicy.skipReason(page("org.mozilla.firefox", "tenki.jp", "org.mozilla.firefox:id/mozac_browser_toolbar_url_view")))
        // Unknown id: a URL-looking text near the top is the address.
        assertNull(BrowserPolicy.skipReason(page("com.brave.browser", "https://tenki.jp/", rid = null)))
        assertEquals("denied-url", BrowserPolicy.skipReason(page("com.microsoft.emmx", "outlook.office.com", rid = null)))
        // A URL far down the page is not an address bar.
        val low = ScreenSnapshot("com.vivaldi.browser", null, 1000, 2000, listOf(n(0, top = 0), n(1, "tenki.jp", top = 1500)))
        assertEquals("no-url", BrowserPolicy.skipReason(low))
    }

    @Test fun privateTabsAreSkipped() {
        assertEquals("private-tab", BrowserPolicy.skipReason(page("com.android.chrome", "tenki.jp", "com.android.chrome:id/url_bar",
            n(2, desc = "Incognito tab"))))
        assertEquals("private-tab", BrowserPolicy.skipReason(page("com.sec.android.app.sbrowser", "tenki.jp", null, n(2, "シークレットモード"))))
        assertEquals("private-tab", BrowserPolicy.skipReason(page("org.mozilla.firefox", "tenki.jp", null, n(2, hint = "Search or enter address (private browsing)"))))
        assertEquals("private-tab", BrowserPolicy.skipReason(page("com.microsoft.emmx", "tenki.jp", null, n(2, "InPrivate"))))
        assertEquals("private-tab", BrowserPolicy.skipReason(page("com.android.chrome", "tenki.jp", activity = "org.chromium.chrome.browser.IncognitoTabbedActivity")))
        assertEquals("private-tab", BrowserPolicy.skipReason(page("com.android.chrome", "tenki.jp", null, n(2, rid = "com.android.chrome:id/incognito_badge"))))
    }

    @Test fun nonBrowsersAreNotChecked() {
        assertNull(BrowserPolicy.skipReason(page("com.android.settings", null)))
    }

    @Test fun browserRecordsKeepTheAddressWithoutQuery() {
        val s = page("com.android.chrome", "https://www.google.com/search?q=secret+thing#frag", "com.android.chrome:id/url_bar",
            n(2, "see https://example.com/a/b?token=abc and more"), n(3, "typed", editable = true, top = 600))
        val r = ScreenRecord.redact(s)
        assertEquals("https://www.google.com/search", r.nodes[1].text)
        assertEquals("see https://example.com/a/b and more", r.nodes[2].text)
        assertEquals(ScreenRecord.INPUT, r.nodes[3].text)
        val line = ScreenRecord.encode(ScreenRecord.build(r, 1L))
        assertFalse(line.contains("secret") || line.contains("token") || line.contains("frag"), line)
        // A bare domain keeps its path.
        assertEquals("tenki.jp/forecast", BrowserPolicy.stripQuery("tenki.jp/forecast?x=1"))
        assertEquals("plain text", BrowserPolicy.stripQuery("plain text"))
    }

    @Test fun nonBrowserRedactionIsUnchanged() {
        val s = ScreenSnapshot("com.android.settings", null, 1000, 2000, listOf(n(0, top = 0), n(1, "https://a.example/x?y=1")))
        assertEquals("https://a.example/x?y=1", ScreenRecord.redact(s).nodes[1].text)
    }
}
