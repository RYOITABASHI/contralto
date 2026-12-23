package dev.contralto.core.collect

import dev.contralto.core.safety.BlockedApps

/**
 * Which screens the opt-in screen collector ([CollectStore], debug op `collect:on`) must never record.
 * When in doubt, skip: a missed sample costs nothing, a recorded private screen is a leak.
 *
 * Four nets, any of which skips:
 *  1. [BlockedApps] (banking, payments, wallets, securities, crypto, authenticators, password managers: the apps
 *     Contralto never operates), on the package and the app label;
 *  2. [EXACT] / [PREFIXES]: messaging, email, SNS, password managers, authenticators, payments, system UI
 *     (keyguard, notification shade, permission dialogs), account sign-in and Contralto itself;
 *  3. [KEYWORDS]: package-name substrings (bank, pay, wallet, mail, messag, chat, auth, card, crypto, coin) and
 *     securities tokens;
 *  4. the owner's protected apps (passed in by the caller).
 */
object CollectPolicy {

    /** Password managers, authenticators, payments, wallets and banks: also never sent to a cloud service ([dev.contralto.core.chatgpt.CloudPolicy]). */
    val MONEY_AUTH_EXACT: Set<String> = setOf(
        // --- password managers / authenticators
        "com.x8bit.bitwarden", "com.bitwarden.android", "com.onepassword.android", "com.lastpass.lpandroid",
        "com.dashlane", "com.keepassdroid", "com.kunzisoft.keepass.free", "com.samsung.android.samsungpass",
        "com.google.android.apps.authenticator2", "com.azure.authenticator", "com.authy.authy",
        "com.duosecurity.duomobile", "com.microsoft.msa.authenticator",
        // --- payments / wallets / banks not in BlockedApps' exact list
        "com.google.android.apps.walletnfcrel", "jp.ne.paypay.android.app", "jp.co.japannetbank.smtapp",
        "jp.co.yuchobank", "com.android.vending", // Play Store: purchase / payment sheets
    )

    val EXACT: Set<String> = MONEY_AUTH_EXACT + setOf(
        // --- messaging
        "jp.naver.line.android", "com.whatsapp", "com.whatsapp.w4b", "org.telegram.messenger", "org.telegram.plus",
        "org.thoughtcrime.securesms", "com.discord", "com.Slack", "com.facebook.orca", "com.facebook.mlite",
        "com.kakao.talk", "com.tencent.mm", "com.tencent.mobileqq", "com.viber.voip", "com.skype.raider",
        "com.microsoft.teams", "com.google.android.apps.messaging", "com.samsung.android.messaging",
        "com.google.android.apps.dynamite", // Google Chat
        "com.google.android.apps.tachyon", // Google Meet (calls)
        "jp.co.cyberagent.cocoro", "com.linecorp.lineworks",
        // --- email
        "com.google.android.gm", "com.google.android.gm.lite", "com.microsoft.office.outlook",
        "com.samsung.android.email.provider", "jp.co.yahoo.android.ymail", "com.yahoo.mobile.client.android.mail",
        "ch.protonmail.android", "com.android.email", "com.fsck.k9", "com.nttdocomo.android.docomomail",
        "com.readdle.spark", "net.thunderbird.android",
        "com.google.android.calendar", "com.samsung.android.calendar", "ws.xsoh.etar",
        "jp.co.nttdocomo.carriermail", "com.kddi.android.cmail", "jp.softbank.mb.mail",
        // --- SNS
        "com.twitter.android", "com.x.android", "com.instagram.android", "com.instagram.barcelona", // Threads
        "com.facebook.katana", "com.facebook.lite", "com.snapchat.android", "com.zhiliaoapp.musically",
        "com.ss.android.ugc.trill", "com.linkedin.android", "com.reddit.frontpage", "xyz.blueskyweb.app",
        "org.joinmastodon.android", "com.pinterest", "jp.mixi", "com.mixi.mixi2", "jp.co.misskey",
        // --- phone, contacts (call logs, people)
        "com.google.android.dialer", "com.samsung.android.dialer", "com.android.dialer",
        "com.google.android.contacts", "com.samsung.android.app.contacts", "com.android.contacts",
        "com.android.server.telecom", "com.samsung.android.incallui",
        // --- system UI: keyguard, notification shade, permission / install dialogs, account sign-in, keyboards
        "com.android.systemui", "android",
        "com.android.permissioncontroller", "com.google.android.permissioncontroller",
        "com.samsung.android.permissioncontroller",
        "com.android.packageinstaller", "com.google.android.packageinstaller",
        "com.google.android.gms", "com.google.android.gsf", "com.samsung.android.biometrics.app.setting",
        "com.samsung.android.honeyboard", "com.google.android.inputmethod.latin", "com.android.credentialmanager",
        // --- Shizuku / Tailscale: their settings are not training material
        "moe.shizuku.privileged.api", "com.tailscale.ipn",
        // --- terminals and shells: their output can hold keys, tokens and file contents
        "dev.shelly.terminal", "com.android.virtualization.terminal", "in.sunilpaulmathew.ashell", "com.android.shell",
        "org.connectbot", "com.sonelli.juicessh", "com.server.auditor.ssh.client",
        // --- AI assistants and agents: conversations, and other agents' own screens
        "com.anthropic.claude", "codex.app", "com.openai.chatgpt", "com.google.android.apps.bard",
        "com.microsoft.copilot", "ai.perplexity.app.android",
    )

    /** The money and password publishers of [PREFIXES]. */
    val MONEY_AUTH_PREFIXES: List<String> = listOf(
        "com.onepassword", "com.agilebits", "com.lastpass", "com.dashlane", "com.keepass", "com.bitwarden",
        "jp.co.rakuten", // all of Rakuten (card, bank, pay, securities, shopping checkout)
        "jp.co.smbc", "jp.co.mufg", "jp.co.bk.mufg", "jp.co.mizuhobank", "jp.co.mizuho", "jp.co.japannetbank",
        "jp.co.sbisec", "com.sbi", "jp.co.sbi", "jp.co.yuchobank", "jp.japanpost.jp_bank", "jp.co.jpbank",
        "jp.co.sonybank", "jp.co.aeonbank", "jp.co.sevenbank", "jp.co.netbk", "jp.co.resona",
        "jp.ne.paypay", "jp.co.paypay", "com.google.android.apps.walletnfcrel",
        "com.samsung.android.spay", "com.samsung.android.samsungpass",
    )

    /** Publisher namespaces (prefix on a namespace boundary). */
    val PREFIXES: List<String> = MONEY_AUTH_PREFIXES + listOf(
        "dev.contralto", // Contralto's own UI (any flavour)
        "com.facebook.", "org.telegram.", "com.discord", "com.slack", "com.whatsapp", "jp.co.yahoo.android.ymail",
        "com.termux", // Termux and its add-ons
        "ai.closepaw", // another agent
    )

    /** Package-name substrings (lower case) that mark money / messaging / auth apps. */
    val MONEY_AUTH_KEYWORDS: List<String> = listOf("bank", "pay", "wallet", "auth", "card", "crypto", "coin")
    val KEYWORDS: List<String> = MONEY_AUTH_KEYWORDS + listOf("mail", "messag", "chat", "term", "tty", "ssh", "shell")

    /** True for a banking, payment, securities, password or authenticator app: the part of this list that is about money and sign-in. */
    fun isMoneyOrAuth(pkg: String, label: String? = null): Boolean {
        val lower = pkg.lowercase()
        return BlockedApps.isBlocked(pkg, label) || pkg in MONEY_AUTH_EXACT || MONEY_AUTH_PREFIXES.any { prefixMatches(lower, it.lowercase()) } ||
            MONEY_AUTH_KEYWORDS.any { lower.contains(it) } || securities(lower)
    }

    /**
     * Why [pkg] must not be recorded, or null when it may be. [label] is the app's label when known;
     * [ownPackage] is Contralto's installed package; [protected] the owner's protected apps.
     */
    fun skipReason(pkg: String?, label: String? = null, ownPackage: String? = null, protected: Set<String> = emptySet()): String? {
        if (pkg.isNullOrBlank()) return "no-package"
        if (pkg == ownPackage) return "own"
        if (pkg in protected) return "protected"
        if (BlockedApps.isBlocked(pkg, label)) return "blocked"
        if (pkg in EXACT) return "denylist"
        val lower = pkg.lowercase()
        if (PREFIXES.any { prefixMatches(lower, it.lowercase()) }) return "denylist"
        if (KEYWORDS.any { lower.contains(it) }) return "keyword"
        if (securities(lower)) return "keyword"
        return null
    }

    fun allowed(pkg: String?, label: String? = null, ownPackage: String? = null, protected: Set<String> = emptySet()): Boolean =
        skipReason(pkg, label, ownPackage, protected) == null

    /**
     * Securities apps: a token "securities", or a token ending in "sec" ("sbisec", "rakuten_sec", "sec.x"), except
     * Samsung Electronics' own "com.sec." namespace (launcher, gallery, files), which holds no securities apps.
     */
    private fun securities(lower: String): Boolean {
        val tokens = lower.split('.', '_')
        return tokens.withIndex().any { (i, t) ->
            t.contains("securities") || (t.endsWith("sec") && !(t == "sec" && i == 1 && tokens[0] == "com"))
        }
    }

    /**
     * Prefix match on a namespace boundary ('.' or '_'), or on any continuation for the [LOOSE] publishers
     * ("jp.co.rakuten" matches "jp.co.rakuten_bank" and "jp.co.rakutenxyz").
     */
    private fun prefixMatches(pkg: String, p: String): Boolean {
        if (!pkg.startsWith(p)) return false
        if (pkg.length == p.length || p.endsWith('.') || p.endsWith('_')) return true
        val next = pkg[p.length]
        return next == '.' || next == '_' || p in LOOSE
    }

    /** Prefixes that match any continuation (a publisher whose every app is excluded). */
    private val LOOSE = setOf("dev.contralto", "jp.co.rakuten", "com.discord", "com.slack", "com.whatsapp", "com.onepassword",
        "com.agilebits", "com.lastpass", "com.dashlane", "com.keepass", "com.bitwarden", "com.sbi", "jp.co.sbi", "jp.co.mufg",
        "jp.co.smbc", "jp.co.mizuho", "jp.co.yuchobank", "jp.co.japannetbank", "jp.co.netbk", "jp.co.resona",
        "jp.co.sonybank", "jp.co.aeonbank", "jp.co.sevenbank", "com.samsung.android.spay")
}
