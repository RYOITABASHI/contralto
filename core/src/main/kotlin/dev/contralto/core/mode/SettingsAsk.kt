package dev.contralto.core.mode

import dev.contralto.core.AppEntry
import dev.contralto.core.i18n.Lang
import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.CrossApp
import dev.contralto.core.safety.ToggleGuard

/**
 * 「設定で、このスマホの型番が分かる画面を出して」: is the command a request to SEE something in the phone's settings?
 * Deterministic, from the words only. The model is asked which page, never whether: asked that, it opened pages for
 * "turn off Wi-Fi" and "wake me at 6:30". When in doubt the answer is no, and the normal loop runs.
 */
object SettingsAsk {
    private val I = RegexOption.IGNORE_CASE

    /** 設定 as a thing, not the verb 「7時に設定して」. */
    private val SETTINGS = Regex("設定(?!し|す|でき|済)|\\bsettings\\b|设置(?!为|成|好|一个|闹钟|提醒)", I)

    /** The phone's own Settings app named as the place to look. */
    private val IN_SETTINGS = Regex(
        "^(?:スマホ|携帯|端末|本体|この電話)?の?設定(?:アプリ|画面)?(?:で|の(?:中|どこ)|から|に)|設定(?:アプリ)?で(?:見|確認|調べ)|" +
            "^in\\s+(?:the\\s+)?settings\\b|\\bin\\s+(?:the\\s+|my\\s+)?settings\\b(?!\\s+(?:of|for))|(?:在|从)(?:手机)?设置(?:里|中)",
        I,
    )

    private const val POLITE = "(?:くれ(?:る|ます|ない|ません)?か?|ください|下さい|ほしい[^、。]{0,6}|欲しい[^、。]{0,6}|もらえ(?:る|ます|ない|ません)?か?|ちょうだい)?"
    /** The command ends by asking to see, open or find out something. */
    private val SEE = Regex(
        "(?:見せ|出し|だし|開い|ひらい|表示し|教え|おしえ|確認し|調べ|移動し|行っ|連れてっ)(?:て|といて)$POLITE[。.!！?？\\s]*$|" +
            "(?:見|確認し|確かめ|知り|調べ|開き|行き)たい[^、。]{0,8}[。.!！?？\\s]*$|どこ[^、。]{0,10}[。.!！?？\\s]*$|" +
            "^(?:please\\s+|can you\\s+|could you\\s+|i(?:'d| would)? (?:want|like) to\\s+|let me\\s+)?(?:show|open|find|see|check|where|which|what|how|take me|bring up|go to|tell me)\\b|" +
            "^(?:请|帮我|麻烦)?(?:打开|显示|进入|调出|找到|看看|查看|告诉我)|在哪",
        I,
    )

    /** A change said as its own request before the "show me" (「Wi-Fiを切ってから設定を開いて」); not 「消してしまった」「つけておける」. */
    private val ALSO_CHANGES = Regex(
        "(?:切っ|消し|止め|とめ|つけ|付け|外し|はずし|削除し|追加し|登録し|解除し|入れ|設定し|セットし|下げ|上げ|変え|戻し|送っ|買っ|払っ|起こし)" +
            "て(?!い|る|た|しま|しょ|ある|も|は|お(?:け|き)|ない)",
    )

    /** Things of the phone its settings are about; needed when the settings app is not named as the place to look. */
    private val TOPIC = Regex(
        "文字|フォント|字[がの]|画面が(?:消|暗|真っ暗|まぶ)|明る|まぶし|ダークモード|壁紙|音量|着信音|通知|バイブ|マナーモード|鳴|サウンド|" +
            "電池|バッテリー|充電|省電力|型番|機種|製造番号|シリアル|IMEI|バージョン|アンドロイド|Android|電話番号|端末|" +
            "容量|ストレージ|ファイル|ギガ|データ通信|モバイル|通信量|電波|スマホ|携帯|スピーカー|音[がをの]|聞こえ|見えにく|見分け|スクロール|省エネ|グーグル|Google|最新|" +
            "SIM|ローミング|機内|Wi-?Fi|ワイファイ|無線|ネットワーク|ルーター|" +
            "Bluetooth|ブルートゥース|イヤホン|ペア|位置情報|居場所|GPS|指紋|顔認証|ロック|暗証番号|アカウント|プリンタ|印刷|" +
            "言語|キーボード|文字入力|日付|時刻|時間帯|時計が|どのアプリ|アプリの(?:一覧|削除|権限)|アプリを(?:消|削除|止|整理)|入ってるアプリ|権限|" +
            "おやすみ|取り込み中|読み上げ|ユーザー補助|アップデート|ソフトウェア|バックアップ|" +
            "\\b(?:font|text size|brightness|dark mode|screen timeout|volume|ringtone|notifications?|battery|charging|model|serial|android version|phone number|" +
            "storage|mobile data|sim|roaming|airplane|wi-?fi|network|bluetooth|location|fingerprint|screen lock|accounts?|printers?|language|keyboard|time zone|accessibility)\\b|" +
            "字体|亮度|深色|音量|铃声|通知|电池|电量|充电|型号|序列号|版本|手机号|存储|流量|漫游|飞行|WLAN|无线|网络|蓝牙|定位|指纹|锁屏|账[户号]|打印|语言|键盘|时区|无障碍",
        I,
    )

    /** Content that is not in the settings, whatever else the sentence says. */
    private val ELSEWHERE = Regex(
        "天気|降水|気温|ニュース|記事|レシピ|映画|番組|漫画|小説|乗換|時刻表|路線|地図|写真|アルバム|動画|メール|予定|残高|決済|支払|注文|商品|値段|" +
            "検索結果|ウェブ|サイト|ブラウザ|" +
            "\\b(?:weather|news|article|recipe|movie|video|photos?|map|e-?mail|calendar|balance|order|price|website|web page)\\b|\\bpage about (?!(?:the |this |my )?(?:phone|device))|" +
            "天气|新闻|文章|照片|视频|地图|邮件|日历|余额|订单|价格|网页",
        I,
    )

    /** Words that are also app names but here mean the phone itself. */
    private val PHONE_WORDS = Regex("(?:この|スマホの)電話|電話番号|時計(?:が|の(?:ずれ|時刻))|Google\\s*(?:の)?アカウント|\\b(?:this |my |the )?phone(?:'s)?(?: number)?\\b|手机", I)

    /** 「…が分かる画面」「…できるところ」 "the screen where …": a page described by what it does, not named by its label. */
    private val DESCRIBED = Regex(
        "(?:[るたいう]|ている|てる)(?:画面|ページ|設定|項目|メニュー|ところ|とこ|場所)|\\b(?:page|screen|settings?|menu|place)\\b.*\\b(?:that|where|which|with)\\b|" +
            "(?:能|可以).*的(?:页面|界面|设置)",
        I,
    )

    /** Asks to see or find out something and asks for no change. */
    fun onlyShows(command: String): Boolean {
        val c = CommandText.nfkc(command)
        val sees = ToggleGuard.asksForPage(c) || (SETTINGS.containsMatchIn(c) && SEE.containsMatchIn(c))
        return sees && !ToggleGuard.asksForChange(c) && !ALSO_CHANGES.containsMatchIn(c)
    }

    /** May the remote model be asked which settings page this command means? */
    fun enters(command: String, apps: List<AppEntry>, lang: Lang = Lang.JA): Boolean {
        val c = CommandText.nfkc(command)
        if (!onlyShows(c)) return false
        // 「設定で、写真や動画が…」: the settings app is named as the place to look, so the content word is only what it is about.
        if (ELSEWHERE.containsMatchIn(c) && !IN_SETTINGS.containsMatchIn(c)) return false
        // 「…をなめらかにする設定が見たい」: a setting described by what it does needs no topic word; 「ゲームの設定を開いて」 does.
        val described = SETTINGS.containsMatchIn(c) && ToggleGuard.asksForPage(c) && DESCRIBED.containsMatchIn(c)
        if (!described && !IN_SETTINGS.containsMatchIn(c) && !TOPIC.containsMatchIn(c)) return false
        // 写真 and 動画 are also names of gallery apps.
        val plain = if (IN_SETTINGS.containsMatchIn(c)) c.replace(ELSEWHERE, " ") else c
        val others = CrossApp.mentions(plain.replace(PHONE_WORDS, " "), apps, lang)
        return others.all { SettingsPages.SETTINGS in it }
    }

    fun describes(command: String): Boolean = DESCRIBED.containsMatchIn(CommandText.nfkc(command))

    /** Words of a model that say it changed something (not 「30秒に設定されています」, which describes). */
    private val CLAIMS_CHANGE = Regex(
        "(?:変更|設定|切り替え|切替|有効化|無効化|削除|追加|解除|登録|更新|調整|保存|選択)(?:を)?(?:し(?:まし)?た|いたしました|しておきました|済み|完了)|" +
            "(?:変え|切り替え|上げ|下げ|消し|切り|つけ|付け|止め|戻し)(?:まし)?た|(?:オン|オフ|有効|無効|モード|く)に?し(?:まし)?た|" +
            "\\b(?:changed|turned|switched|enabled|disabled|increased|decreased|updated|adjusted|deleted|removed|added|saved)\\b|\\bI(?:'ve| have)? set\\b|^set\\b|" +
            "(?:已|了)(?:经)?(?:更改|修改|关闭|开启|启用|禁用|切换|调大|调小|调高|调低|设置为|设为|删除|添加)|(?:更改|修改|关闭|开启|切换|调大|调小|设置)(?:了|好了)",
        I,
    )

    /**
     * Must the model's closing words be replaced by a neutral sentence? For a command that only shows something: its
     * summary of a "show me the page" always ([done]), anything else when it claims a change.
     */
    fun neutral(command: String, words: String, done: Boolean): Boolean =
        onlyShows(command) && ((done && ToggleGuard.asksForPage(command)) || CLAIMS_CHANGE.containsMatchIn(words))
}
