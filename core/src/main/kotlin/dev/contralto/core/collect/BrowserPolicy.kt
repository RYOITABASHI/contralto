package dev.contralto.core.collect

import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode

/**
 * Browser screens for the screen collector. A browser can show any site, including the mail, bank, SNS and payment
 * sites the owner excluded, so a browser screen is recorded only when its address can be read and is not denied.
 * Fail closed: no readable URL, a private / incognito tab, or a denied host or path → skip.
 */
object BrowserPolicy {

    val BROWSERS: Set<String> = setOf(
        "com.android.chrome", "com.chrome.beta", "com.chrome.dev", "com.chrome.canary", "org.chromium.chrome",
        "com.sec.android.app.sbrowser", "com.sec.android.app.sbrowser.beta",
        "org.mozilla.firefox", "org.mozilla.firefox_beta", "org.mozilla.fenix", "org.mozilla.focus", "org.mozilla.klar",
        "com.microsoft.emmx", "com.microsoft.emmx.beta", "com.brave.browser", "com.brave.browser_beta",
        "com.opera.browser", "com.opera.mini.native", "com.opera.gx", "com.vivaldi.browser",
        "com.duckduckgo.mobile.android", "com.kiwibrowser.browser", "com.UCMobile.intl", "com.yandex.browser",
        "jp.co.yahoo.android.ybrowser", "com.google.android.googlequicksearchbox", // Google app (web results)
        "com.ecosia.android", "mark.via.gp", "com.mi.globalbrowser",
    )

    /** Address-bar resource ids (entry name, after ":id/") of known browsers. */
    private val URL_IDS = setOf(
        "url_bar", "location_bar_edit_text", "location_bar", "sbrowser_url_bar", "url_field", "url",
        "mozac_browser_toolbar_url_view", "omnibarTextInput", "search_box", "address_bar", "addressbar",
    )

    /** Text that names a private tab (Chrome incognito, Samsung secret mode, Firefox / Edge / Brave private). */
    private val PRIVATE = Regex(
        "incognito|inprivate|private (tab|browsing|window|mode)|secret mode|シークレット|プライベート(タブ|ブラウジング|モード)|" +
            "无痕|隐身|隐私模式",
        RegexOption.IGNORE_CASE,
    )

    /** A URL or bare domain (the omnibox often shows "example.com/path"). Group 1: host, 2: path. */
    private val URL = Regex(
        """^\s*(?:[a-z][a-z0-9+.-]*://)?(?:[^\s/@]+@)?((?:[a-z0-9-]+\.)+[a-z]{2,}|localhost|\d{1,3}(?:\.\d{1,3}){3})(?::\d+)?(/[^\s?#]*)?(?:[?#]\S*)?\s*$""",
        RegexOption.IGNORE_CASE,
    )

    /** Host substrings that deny the screen (mail, money, SNS / messaging, sign-in). */
    private val HOST_WORDS = listOf(
        "mail", "outlook", "hotmail", "live.com", "bank", "ginko", "ginkou", "pay", "wallet", "card", "securities",
        "shoken", "syoken", "sbi", "rakuten", "smbc", "mufg", "mizuho", "yucho", "jp-bank", "resona", "coin", "crypto",
        "twitter", "facebook", "instagram", "threads", "tiktok", "line.me", "discord", "slack", "messenger", "whatsapp",
        "telegram", "linkedin", "note.com", "accounts.google", "myaccount", "login", "signin", "sign-in", "auth",
        "account", "passport", "password", "bitwarden", "1password", "lastpass",
    )

    /** Exact hosts (or their subdomains). */
    private val HOSTS = listOf("x.com", "t.co", "t.me", "fb.com", "fb.me", "wa.me", "line.me", "lin.ee", "bsky.app", "pixiv.net",
        "chat.openai.com", "chatgpt.com", "claude.ai", "gemini.google.com", "teams.microsoft.com", "web.skype.com")

    /** Path segments that deny the screen (sign-in, checkout, account). */
    private val PATH = Regex(
        "(^|/)(login|log-in|signin|sign-in|signup|sign-up|auth|oauth2?|sso|account|accounts|myaccount|mypage|my|profile|" +
            "settings|password|checkout|cart|basket|buy|payment|payments|pay|billing|order|orders|wallet|ap/signin|gp/buy|" +
            "gp/cart|messages?|inbox|mail|dm|chat)(/|$|\\.)",
        RegexOption.IGNORE_CASE,
    )

    fun isBrowser(pkg: String?): Boolean = pkg != null && pkg in BROWSERS

    /** The address-bar node of a browser screen, or null when none can be found. */
    fun urlNode(s: ScreenSnapshot): UiNode? {
        s.nodes.firstOrNull { n -> n.resourceId?.substringAfter(":id/")?.let { it in URL_IDS } == true && looksLikeUrl(n.text) }
            ?.let { return it }
        // Generic: a URL-looking text near the top of the screen.
        val top = if (s.screenHeight > 0) s.screenHeight / 4 else Int.MAX_VALUE
        return s.nodes.firstOrNull { n -> n.bounds.top < top && n.visibleToUser && looksLikeUrl(n.text) }
    }

    fun looksLikeUrl(text: String?): Boolean = text != null && URL.matches(text) && text.trim().contains('.')

    /** Why a browser screen must not be recorded (null: it may). Call on the snapshot before redaction. */
    fun skipReason(s: ScreenSnapshot): String? {
        if (!isBrowser(s.packageName)) return null
        if (isPrivate(s)) return "private-tab"
        val url = urlNode(s)?.text ?: return "no-url"
        return if (deniedUrl(url)) "denied-url" else null
    }

    fun isPrivate(s: ScreenSnapshot): Boolean =
        s.activityName?.contains("incognito", ignoreCase = true) == true ||
            s.nodes.any { n ->
                n.resourceId?.contains("incognito", ignoreCase = true) == true ||
                    listOfNotNull(n.text, n.contentDescription, n.hintText).any { PRIVATE.containsMatchIn(it) }
            }

    /** True when [url] (full URL or bare domain/path) points at a denied site or page; an unparsable one is denied. */
    fun deniedUrl(url: String): Boolean {
        val m = URL.matchEntire(url.trim()) ?: return true
        val host = m.groupValues[1].lowercase()
        val path = m.groupValues[2].lowercase()
        if (HOST_WORDS.any { host.contains(it) }) return true
        if (HOSTS.any { host == it || host.endsWith(".$it") }) return true
        if (host.startsWith("m.") && HOSTS.any { host.removePrefix("m.") == it }) return true
        return PATH.containsMatchIn(path)
    }

    /** "https://h/p?q#f" → "https://h/p"; texts that are not URLs are kept. */
    fun stripQuery(text: String): String =
        if (looksLikeUrl(text)) text.trim().replace(Regex("[?#].*$"), "") else text.replace(INLINE_QUERY, "$1")

    /** A URL inside running text: its query / fragment goes. */
    private val INLINE_QUERY = Regex("""((?:https?://)?(?:[a-z0-9-]+\.)+[a-z]{2,}(?:/[^\s?#]*)?)[?#]\S*""", RegexOption.IGNORE_CASE)
}
