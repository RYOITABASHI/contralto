package dev.contralto.core.safety

import dev.contralto.core.rules.CommandText

/**
 * Apps Contralto must never operate: banking, payments, wallets, securities / crypto, credit,
 * authenticators and password managers.
 *
 * Three independent checks, any of which blocks:
 *  1. exact package names,
 *  2. publisher namespace prefixes (a bank's namespace only holds banking apps),
 *  3. tokens in the package name / words in the app label ("bank", "wallet", 銀行, ペイ, …).
 *
 * The international entries in [EXACT] marked "ClosePaw" are taken from ClosePaw's
 * app_tiers.json (Copyright 2026 ClosePaw Authors, Apache License 2.0; see NOTICE).
 * The other entries are best knowledge and are backed up by the prefix and keyword checks.
 */
object BlockedApps {

    val EXACT: Set<String> = setOf(
        // --- ClosePaw (Apache-2.0): banks, brokers, crypto, payments, wallets, password managers, authenticators
        "com.chase.sig.android", "com.bankofamerica.cashpromobile", "com.wf.wellsfargomobile",
        "com.citi.citimobile", "com.usaa.mobile.android.usaa", "com.schwab.mobile", "com.ally.MobileBanking",
        "com.capitalone.mobile", "com.discover.mobile", "com.tdameritrade.android", "com.robinhood.android",
        "com.etrade.mobilepro.activity", "com.fidelity.android", "com.coinbase.android", "com.binance.dev",
        "piuk.blockchain.android", "com.kraken.trade", "io.metamask", "com.phantom",
        "com.paypal.android.p2pmobile", "com.venmo", "com.squareup.cash", "com.zellepay.zelle",
        "com.google.android.apps.walletnfcrel", "com.samsung.android.spay", "com.apple.android.applepay",
        "com.onepassword.android", "com.lastpass.lpandroid", "com.bitwarden.android", "com.dashlane",
        "com.keepass2android.keepass2android", "com.google.android.apps.authenticator2", "com.authy.authy",
        "com.duosecurity.duomobile", "com.microsoft.msa.authenticator",
        // --- additions
        "com.azure.authenticator", // Microsoft Authenticator
        "com.samsung.android.spayfw", // Samsung Pay framework
        "com.samsung.android.samsungpass", // Samsung Pass (password manager)
        "com.google.android.apps.nbu.paisa.user", // Google Pay (India)
        "com.google.android.gms.pay.sidecar", // Google Pay helper
        "jp.ne.paypay.android.app", // PayPay
        "jp.co.rakuten.pay", // 楽天ペイ
        "jp.co.smbc.direct", // 三井住友銀行
        "jp.co.smbc.web21sp", // SMBC Web21
        "jp.co.netbk", // 住信SBIネット銀行 / ドコモSMTBネット銀行
        "jp.co.netbk.netbanking.biz", // 同 法人
        "jp.co.resona_gr.ss.SmartApp", // りそな
        "jp.co.saisoncard.android.saisonportal", // セゾンカード
        "jp.co.aiful.aifulapp", // アイフル
        "jp.co.orix.credit.nextage.prod202201", // オリックス・クレジット
        "jp.bc_pay.mobile_regi.android", // BCペイ POS
        "jp.auone.wallet", // au PAY
        "com.eg.android.AlipayGphone", // 支付宝 Alipay
        "hk.alipay.wallet", // AlipayHK
        "com.unionpay", // 云闪付 UnionPay
        "com.icbc", // 中国工商银行
        "com.chinamworld.main", // 中国建设银行
        "com.android.bankabc", // 中国农业银行
        "com.chinamworld.bocmbci", // 中国银行
        "cmb.pb", // 招商银行
    )

    /** Publisher namespaces that only hold money apps. */
    val PREFIXES: List<String> = listOf(
        "jp.ne.paypay.", // PayPay, PayPay銀行, PayPay証券, PayPayカード
        "jp.co.paypay", // PayPay group (alt namespace)
        "jp.co.rakuten_bank", "jp.co.rakuten_sec", "jp.co.rakuten.pay", "jp.co.rakuten.rakutencard",
        "jp.co.smbc", "com.smbc_card", "jp.co.smbcnikko", "jp.co.smbc_nikko",
        "jp.co.mufg", "jp.co.bk.mufg", "jp.co.bk.", "jp.mufg",
        "jp.co.mizuhobank", "jp.co.mizuho",
        "jp.co.jp_bank", "jp.japanpost.jp_bank", "jp.co.jpbank",
        "jp.co.sonybank", "jp.co.sbisec", "jp.co.sbishinseibank", "jp.co.netbk",
        "jp.co.resona", "jp.co.resonabank",
        "jp.co.jibunbank", "jp.auone.wallet", "jp.auone.aupay",
        "com.nttdocomo.android.dpay", "com.nttdocomo.android.dpoint.pay",
        "jp.co.monex", "jp.co.matsui", "jp.co.nomura", "jp.co.daiwa",
        "jp.coincheck", "jp.bitflyer", "jp.co.bitbank", "jp.co.gmo_coin", "jp.co.sbivc",
        "jp.co.aeonbank", "jp.co.sevenbank", "jp.co.saisoncard", "jp.co.jcb", "jp.co.aiful", "jp.co.orix.credit",
        "com.paypal.", "com.coinbase.", "com.binance.",
        "com.unionpay.",
    )

    /** Package-name tokens (split on '.' and '_') that indicate a money / auth app. */
    private val PKG_TOKEN = Regex("bank|banking|wallet|authenticator|crypto|bitcoin|^pay$|^paypay$|^dpay|^aupay$|^spay$", RegexOption.IGNORE_CASE)

    /** Label words (checked on the NFKC / lower-cased label). */
    private val LABEL_WORDS = Regex(
        "銀行|ぎんこう|バンク|bank|ゆうちょ|通帳|証券|ウォレット|wallet|ペイ(?!ント)|\\bpay\\b|paypay|払い|決済|送金|" +
            "クレジット|カード会員|authenticator|認証アプリ|パスワード|password|暗号資産|仮想通貨|crypto|bitcoin|ビットコイン|" +
            "银行|支付宝|钱包|证券|云闪付|信用卡|理财|密码|数字货币|加密货币|比特币",
        RegexOption.IGNORE_CASE,
    )

    fun isBlockedPackage(packageName: String?): Boolean {
        if (packageName.isNullOrBlank()) return false
        if (packageName in EXACT) return true
        val lower = packageName.lowercase()
        if (PREFIXES.any { prefixMatches(lower, it.lowercase()) }) return true
        return lower.split('.', '_').any { it.isNotEmpty() && PKG_TOKEN.containsMatchIn(it) && !tokenAllowed(it) }
    }

    fun isBlockedLabel(label: String?): Boolean {
        if (label.isNullOrBlank()) return false
        return LABEL_WORDS.containsMatchIn(CommandText.nfkc(label).lowercase())
    }

    /** True when either the package or the label marks the app as a money / auth app. */
    fun isBlocked(packageName: String?, label: String? = null): Boolean =
        isBlockedPackage(packageName) || isBlockedLabel(label)

    /** Prefix match on a namespace boundary: "jp.co.daiwa" matches "jp.co.daiwa.x" but not "jp.co.daiwahouse". */
    private fun prefixMatches(pkg: String, p: String): Boolean {
        if (!pkg.startsWith(p)) return false
        if (pkg.length == p.length || p.endsWith('.') || p.endsWith('_')) return true
        val next = pkg[p.length]
        return next == '.' || next == '_'
    }

    // Tokens that contain a keyword but are known-harmless.
    private fun tokenAllowed(token: String): Boolean = token == "wallpaper" || token.startsWith("wallpaper")
}
