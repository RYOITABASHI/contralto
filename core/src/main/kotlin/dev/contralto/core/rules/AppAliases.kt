package dev.contralto.core.rules

import dev.contralto.core.AppEntry

/**
 * Built-in spoken names for common apps, keyed by **package name**.
 *
 * Spoken forms rarely equal launcher labels (P0, prototype/RESULTS.md failure mode 1): クローム vs "Chrome",
 * プレイストア vs "Google Play Store", 地図 vs "Maps", せってい vs 設定. [CommandText.fold] already bridges
 * full-width / half-width and katakana / hiragana, so one kana spelling covers both; written kanji forms and
 * Latin spellings must be listed explicitly. Seeded from `ALIASES` in prototype/contralto_p0.py and
 * prototype/fixtures/apps.json, plus common Japanese apps.
 *
 * The labels are a fallback for apps installed under an unknown package name (e.g. a vendor build of
 * Chrome) whose launcher label is one of the known ones.
 *
 * Names are Japanese, English and Simplified Chinese. The device's own label (any language) always ranks above these
 * ([AppMatcher]), so on an English or Chinese phone the label the user sees wins; these only bridge what people say
 * to what the launcher shows (クローム → Chrome, stopwatch → Clock, 设置 → Settings on a Japanese phone).
 */
object AppAliases {

    /** Several packages that are "the same app" for a speaker (e.g. Samsung / Google / AOSP clocks). */
    private class Group(val names: List<String>, val packages: List<String>, val labels: List<String> = emptyList())

    private val GROUPS = listOf(
        Group(listOf("設定", "せってい", "settings", "セッティング", "セッティングス", "設定画面", "设置", "系统设置"), listOf("com.android.settings"), listOf("Settings", "設定", "设置")),
        Group(
            listOf("カメラ", "camera", "相机", "照相机"),
            listOf("com.sec.android.app.camera", "com.android.camera2", "com.android.camera", "com.google.android.GoogleCamera"),
            listOf("Camera", "カメラ", "相机"),
        ),
        Group(
            listOf(
                "時計", "とけい", "clock", "クロック", "アラーム", "タイマー", "ストップウォッチ", "目覚まし",
                "alarm", "alarms", "timer", "stopwatch", "worldclock", "时钟", "闹钟", "计时器", "定时器", "秒表",
            ),
            listOf("com.sec.android.app.clockpackage", "com.google.android.deskclock", "com.android.deskclock"),
            listOf("Clock", "時計", "时钟"),
        ),
        Group(
            listOf("電卓", "でんたく", "計算機", "けいさんき", "calculator", "カリキュレーター", "カルキュレーター", "计算器"),
            listOf("com.sec.android.app.popupcalculator", "com.google.android.calculator", "com.android.calculator2"),
            listOf("Calculator", "電卓", "計算機", "计算器"),
        ),
        Group(listOf("クローム", "クロム", "グーグルクローム", "chrome", "googlechrome", "ブラウザ", "ブラウザー", "browser", "谷歌浏览器", "浏览器"), listOf("com.android.chrome"), listOf("Chrome")),
        Group(listOf("ユーチューブ", "ようつべ", "youtube", "油管"), listOf("com.google.android.youtube"), listOf("YouTube")),
        Group(listOf("ユーチューブミュージック", "youtubemusic", "ytmusic"), listOf("com.google.android.apps.youtube.music"), listOf("YT Music", "YouTube Music")),
        Group(listOf("ギャラリー", "gallery", "画像", "がぞう", "写真", "しゃしん", "アルバム", "图库", "相册", "照片"), listOf("com.sec.android.gallery3d"), listOf("Gallery", "ギャラリー", "图库", "相册")),
        Group(listOf("グーグルフォト", "フォト", "photos", "googlephotos", "谷歌相册"), listOf("com.google.android.apps.photos"), listOf("Photos", "フォト", "Google 相册")),
        Group(listOf("マップ", "地図", "ちず", "グーグルマップ", "グーグル地図", "maps", "googlemaps", "map", "谷歌地图", "地图"), listOf("com.google.android.apps.maps"), listOf("Maps", "マップ", "地图")),
        Group(listOf("ジーメール", "gmail", "谷歌邮箱"), listOf("com.google.android.gm"), listOf("Gmail")),
        Group(listOf("カレンダー", "calendar", "日历"), listOf("com.samsung.android.calendar", "com.google.android.calendar"), listOf("Calendar", "カレンダー", "日历")),
        Group(
            listOf("プレイストア", "playストア", "グーグルプレイ", "グーグルプレイストア", "playstore", "googleplay", "googleplaystore", "谷歌商店"),
            listOf("com.android.vending"),
            listOf("Play Store", "Play ストア", "Google Play Store", "Google Play ストア"),
        ),
        Group(listOf("ギャラクシーストア", "galaxystore", "三星应用商店"), listOf("com.sec.android.app.samsungapps"), listOf("Galaxy Store")),
        Group(listOf("ライン", "line"), listOf("jp.naver.line.android"), listOf("LINE")),
        Group(listOf("ツイッター", "エックス", "twitter", "x", "推特"), listOf("com.twitter.android"), listOf("X")),
        Group(listOf("インスタ", "インスタグラム", "instagram"), listOf("com.instagram.android"), listOf("Instagram")),
        Group(listOf("電話", "でんわ", "phone", "ダイヤル", "dialer", "电话", "拨号"), listOf("com.samsung.android.dialer", "com.google.android.dialer"), listOf("Phone", "電話", "电话")),
        Group(listOf("連絡先", "れんらくさき", "contacts", "アドレス帳", "联系人", "通讯录"), listOf("com.samsung.android.app.contacts", "com.google.android.contacts"), listOf("Contacts", "連絡先", "联系人")),
        Group(
            listOf("メッセージ", "messages", "sms", "エスエムエス", "ショートメール", "ショートメッセージ", "textmessages", "信息", "短信"),
            listOf("com.samsung.android.messaging", "com.google.android.apps.messaging"),
            listOf("Messages", "メッセージ", "信息", "短信"),
        ),
        Group(
            listOf("マイファイル", "ファイル", "ファイルマネージャー", "myfiles", "files", "filemanager", "我的文件", "文件管理"),
            listOf("com.sec.android.app.myfiles", "com.google.android.apps.nbu.files"),
            listOf("My Files", "マイファイル", "我的文件"),
        ),
        Group(listOf("ボイスレコーダー", "録音", "ろくおん", "voicerecorder", "recorder", "录音机", "录音"), listOf("com.sec.android.app.voicenote"), listOf("Voice Recorder", "ボイスレコーダー", "录音机")),
        Group(listOf("グーグル", "google", "谷歌"), listOf("com.google.android.googlequicksearchbox"), listOf("Google")),
        Group(listOf("ドライブ", "グーグルドライブ", "drive", "googledrive", "谷歌云端硬盘", "云端硬盘"), listOf("com.google.android.apps.docs"), listOf("Drive", "ドライブ", "云端硬盘")),
        Group(listOf("スプレッドシート", "sheets", "googlesheets", "谷歌表格"), listOf("com.google.android.apps.docs.editors.sheets"), listOf("Sheets", "スプレッドシート")),
        Group(listOf("キープ", "keep", "googlekeep", "keepnotes"), listOf("com.google.android.keep"), listOf("Keep メモ", "Keep Notes", "Keep 记事")),
        Group(listOf("グーグルミート", "ミート", "meet"), listOf("com.google.android.apps.tachyon"), listOf("Meet")),
        Group(listOf("ワンドライブ", "onedrive"), listOf("com.microsoft.skydrive"), listOf("OneDrive")),
        Group(listOf("ズーム", "zoom"), listOf("us.zoom.videomeetings"), listOf("Zoom")),
        Group(listOf("通訳", "つうやく", "interpreter", "传译"), listOf("com.samsung.android.app.interpreter"), listOf("通訳", "Interpreter", "传译")),
        Group(listOf("ビクスビー", "bixby"), listOf("com.samsung.android.bixby.agent"), listOf("Bixby")),
        Group(listOf("アマゾン", "amazon"), listOf("com.amazon.mShop.android.shopping", "jp.amazon.mShop.android.shopping"), listOf("Amazon")),
        Group(listOf("スポティファイ", "spotify"), listOf("com.spotify.music"), listOf("Spotify")),
        Group(listOf("ネットフリックス", "ネトフリ", "netflix", "网飞"), listOf("com.netflix.mediaclient"), listOf("Netflix")),
        Group(listOf("スラック", "slack"), listOf("com.Slack"), listOf("Slack")),
        Group(listOf("ディスコード", "discord"), listOf("com.discord"), listOf("Discord")),
        Group(listOf("チャットジーピーティー", "chatgpt"), listOf("com.openai.chatgpt"), listOf("ChatGPT")),
        Group(listOf("クロード", "claude"), listOf("com.anthropic.claude"), listOf("Claude")),
        Group(listOf("ジェミニ", "gemini"), listOf("com.google.android.apps.bard"), listOf("Gemini")),
        Group(listOf("ノート", "サムスンノート", "samsungnotes", "三星笔记"), listOf("com.samsung.android.app.notes"), listOf("Samsung Notes", "三星笔记")),
        // Apps common on Chinese-language phones (launch only; payment apps are blocked, see BlockedApps).
        Group(listOf("微信", "wechat", "weixin", "ウィーチャット"), listOf("com.tencent.mm"), listOf("微信", "WeChat")),
        Group(listOf("qq"), listOf("com.tencent.mobileqq"), listOf("QQ")),
        Group(listOf("微博", "weibo"), listOf("com.sina.weibo"), listOf("微博", "Weibo")),
        Group(listOf("抖音", "douyin"), listOf("com.ss.android.ugc.aweme"), listOf("抖音")),
        Group(listOf("ティックトック", "tiktok"), listOf("com.zhiliaoapp.musically", "com.ss.android.ugc.trill"), listOf("TikTok")),
        Group(listOf("哔哩哔哩", "b站", "bilibili", "ビリビリ"), listOf("tv.danmaku.bili"), listOf("哔哩哔哩", "bilibili")),
        Group(listOf("百度", "baidu"), listOf("com.baidu.searchbox"), listOf("百度")),
        Group(listOf("高德地图", "高德", "amap"), listOf("com.autonavi.minimap"), listOf("高德地图", "Amap")),
    )

    /** package name → spoken names (written forms; match with [matchKey]). */
    val byPackage: Map<String, List<String>> = GROUPS.flatMap { g -> g.packages.map { it to g.names } }.toMap()

    private val byLabel: Map<String, List<String>> =
        GROUPS.flatMap { g -> g.labels.map { matchKey(it) to g.names } }.toMap()

    private val groupByPackage: Map<String, Group> = GROUPS.flatMap { g -> g.packages.map { it to g } }.toMap()

    /**
     * The brain sometimes emits a well-known package that is not installed (com.google.android.deskclock on a
     * Samsung phone). Returns the installed app of the same group, or null if there is none or [pkg] is installed.
     */
    fun installedEquivalent(pkg: String, apps: List<AppEntry>): AppEntry? {
        if (apps.any { it.packageName == pkg }) return null
        val g = groupByPackage[pkg] ?: return null
        return apps.filter { it.packageName in g.packages }.distinctBy { it.packageName }.singleOrNull()
    }

    /** [a] and [b] are spoken names of the same app group (e.g. 「カレンダー」 and "calendar"). */
    fun sameGroup(a: String, b: String): Boolean {
        val ka = matchKey(a); val kb = matchKey(b)
        return GROUPS.any { g -> g.names.map(::matchKey).let { ka in it && kb in it } }
    }

    /** System apps every Android phone has, even when no launcher entry carries them under a name the user says. */
    private val ALWAYS_PRESENT = setOf("com.android.settings")

    fun isAlwaysPresent(pkg: String): Boolean = pkg in ALWAYS_PRESENT

    /**
     * [name] (the whole name, e.g. 「設定」 "Settings" 「设置」 「電卓」) is a built-in name of an app group: the group's
     * package that is installed ([apps], any label), else one every phone has ([ALWAYS_PRESENT]). Null otherwise.
     */
    fun systemApp(name: String, apps: List<AppEntry>): String? {
        val k = matchKey(name)
        if (k.isEmpty()) return null
        val g = GROUPS.firstOrNull { g -> g.names.any { matchKey(it) == k } } ?: return null
        g.packages.firstOrNull { p -> apps.any { it.packageName == p } }?.let { return it }
        return g.packages.firstOrNull { it in ALWAYS_PRESENT }
    }

    /** Built-in spoken names for [app]: by package first, else by its launcher label. Empty if unknown. */
    fun forApp(app: AppEntry): List<String> = byPackage[app.packageName] ?: byLabel[matchKey(app.label)] ?: emptyList()
}
