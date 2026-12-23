package dev.contralto.core.i18n

/**
 * What Contralto says about split screen, layouts, the background display, driving (Google Maps navigation) and forgotten
 * app choices, in the language of the command ([of]). [Ja] is exactly the text these features were written with.
 */
sealed class ModeMessages {
    // ---- split screen / background (Panes, ExecutionSurfaces)
    /** Joins app labels in a sentence (「マップとYouTube」). */
    abstract val and: String
    abstract fun namedNotShown(apps: String): String
    abstract val mediaPlaying: String
    abstract val keepScreen: String
    /** A command that ran on the invisible display is finished and has no words of its own. */
    abstract val doneInBackground: String
    /** Said when a command on the invisible display begins and takes more than one quick step. */
    abstract val startedInBackground: String
    abstract val noHomeInPane: String
    abstract val waitForKeyboard: String
    abstract val splitEnded: String
    abstract fun splitNoPane(problem: String): String
    abstract fun cannotBackground(problem: String): String
    abstract val layoutNeedsScreen: String
    abstract val showWhileSplit: String
    /** 「表で見せて」: the background result is on the owner's screen now / there is none / it did not work. */
    abstract val resultShown: String
    abstract val noResultToShow: String
    abstract val resultNotShown: String
    abstract val layoutChanged: String
    abstract val noVirtualDisplay: String
    /** ShizukuShell.Status by name: READY, NOT_RUNNING, NO_PERMISSION, TOO_OLD. */
    abstract fun shizuku(status: String): String

    // ---- layouts (Layouts, LayoutBuilder)
    abstract val hiddenSplit: String
    abstract val notSplittable: String
    abstract val noShizukuForLayout: String
    /** A split with a protected app (setting 「保護するアプリ」): Contralto does not rebuild it. */
    abstract val keepProtected: String
    abstract fun appNotFound(name: String): String
    abstract fun tripleAsk(a: String, b: String, c: String): String
    abstract val cancelled: String
    abstract val splitDone: String
    abstract fun splitOther(wantStacked: Boolean, gotStacked: Boolean): String
    abstract val keptHiddenSplit: String
    abstract fun couldNotOpen(app: String): String
    abstract fun openedFullscreen(app: String): String
    abstract val couldNotOpenAny: String
    abstract val leftAsIs: String
    abstract fun popupOpened(app: String): String
    abstract fun popupFailed(app: String): String
    abstract fun popupMaximized(app: String): String
    abstract fun popupMaximizeFailed(app: String): String
    abstract val notSplit: String
    abstract val splitExited: String
    abstract val splitExitFailed: String

    // ---- remembered app choices
    abstract fun choiceForgotten(word: String): String
    abstract fun choiceNothing(word: String): String

    // ---- driving
    abstract fun startNavQuestion(place: String): String
    abstract fun changeDestQuestion(place: String): String
    abstract fun addStopQuestion(place: String): String
    /** [codes]: google.navigation avoid letters (t tolls, h highways, f ferries). */
    abstract fun avoidQuestion(codes: String): String
    abstract val startNavigationQuestion: String
    abstract val stopNavigationQuestion: String
    abstract fun pressQuestion(label: String): String
    abstract fun navStarted(place: String): String
    abstract val navNotStarted: String
    abstract val destUnknown: String
    abstract val routeChanged: String
    abstract val navEnded: String
    abstract val navEndNotFound: String
    abstract val noMapsOnScreen: String
    abstract val navUnreadable: String
    abstract val drivingOnlyNav: String
    abstract fun etaFull(mins: String, arrival: String): String
    abstract fun etaArrival(arrival: String): String
    abstract fun etaMinutes(mins: String): String
    abstract fun remaining(distance: String): String
    abstract fun nextTurn(distance: String?, banner: String): String
    abstract fun route(via: String): String

    // ---- device status (DeviceStatus)
    abstract val wifiConnected: String
    abstract val wifiOnNotConnected: String
    abstract val wifiOff: String
    abstract val bluetoothOn: String
    abstract val bluetoothOff: String
    abstract fun battery(level: Int, charging: Boolean): String
    abstract val internetWifi: String
    abstract val internetMobile: String
    abstract val internetNone: String
    abstract fun time(hour: Int, minute: Int): String
    /** [weekday]: ISO, Monday = 1 … Sunday = 7. */
    abstract fun date(month: Int, day: Int, weekday: Int): String
    abstract fun volume(percent: Int): String
    abstract val volumeMuted: String
    abstract val ringerNormal: String
    abstract val ringerVibrate: String
    abstract val ringerSilent: String
    abstract fun onOff(name: String, on: Boolean): String
    abstract val airplaneMode: String
    abstract val mobileData: String
    abstract val location: String
    abstract val doNotDisturb: String
    abstract val statusUnknown: String

    // ---- settings pages (SettingsPages) and the brain-loop guard (LoopGuard)
    abstract fun settingsOpened(page: dev.contralto.core.mode.SettingsPages.Page): String
    /** The page's name as it is said ([settingsOpened]) and as [dev.contralto.core.mode.SettingsPages.byName] uses it. */
    abstract fun settingsName(page: dev.contralto.core.mode.SettingsPages.Page): String
    /** The end of a command that only asked to see something: never the model's own words about what it did. */
    abstract val pageShown: String
    /** No activity for the page (nor its fallbacks) on this device. */
    abstract val settingsNotAvailable: String
    /** Opened, but the split's Settings pane did not take it (the split got hidden). */
    abstract val settingsPaneLost: String
    /** Started, but the page closed again by itself. */
    abstract val settingsClosed: String
    abstract val loopStopped: String
    abstract val tooManyBacks: String

    // ---- spoken arithmetic (Arithmetic)
    abstract val divByZero: String
    abstract fun arithResult(value: String, approx: Boolean): String
    abstract fun negative(abs: String): String

    object Ja : ModeMessages() {
        override val and = "と"
        override fun namedNotShown(apps: String) = "${apps}は今の画面に見えていないので、バックグラウンドで開きます。画面はこのままです"
        override val mediaPlaying = "再生中の画面には触らずに、バックグラウンドで実行します。画面はこのままです"
        override val keepScreen = "今の画面はこのままにして、バックグラウンドで実行します"
        override val doneInBackground = "バックグラウンドで実行しました"
        override val startedInBackground = "バックグラウンドで進めます"
        override val noHomeInPane = "分割画面の片側にはホーム画面を出せません。分割をやめるときは、真ん中の仕切りを端まで動かしてください"
        override val waitForKeyboard = "キーボードを使い終わったら続けます"
        override val splitEnded = "分割表示が終わったので止めました"
        override fun splitNoPane(problem: String) = "分割画面のどちらも使わずには実行できません: $problem"
        override fun cannotBackground(problem: String) = "バックグラウンドでは実行できません: $problem"
        override val layoutNeedsScreen = "画面の配置を変えるには、「表で」を付けてもう一度頼んでください"
        override val showWhileSplit = "分割画面のどちら側に出すか、またはポップアップで開くかは、まだ選べません。画面を一つにしてからもう一度言ってください"
        override val resultShown = "結果を画面に出しました"
        override val noResultToShow = "バックグラウンドの結果は残っていません"
        override val resultNotShown = "結果を画面に出せませんでした"
        override val layoutChanged = "分割画面の配置が変わってしまいました。元に戻すのはお任せします。この方法での起動はやめて、バックグラウンドで実行します"
        override val noVirtualDisplay = "バックグラウンドの画面を作れませんでした"
        override fun shizuku(status: String) = when (status) {
            "READY" -> "Shizuku: 使用可能"
            "NOT_RUNNING" -> "Shizuku が起動していません（Shizuku アプリで開始してください）"
            "NO_PERMISSION" -> "Shizuku の許可がありません（Contralto に許可を与えてください）"
            else -> "Shizuku が古すぎます（v11 以降が必要）"
        }

        override val hiddenSplit = "前の分割画面が残っています。解除して新しく作りますか？"
        override val notSplittable = "このアプリは2画面に対応していません。全画面かポップアップで開きますか？"
        override val noShizukuForLayout = "Shizuku が使えないので、画面の分割はできません"
        override val keepProtected = "保護しているアプリの画面はそのままにするので、画面の分け方は変えません"
        override fun appNotFound(name: String) = "「${name}」というアプリが見つかりませんでした"
        override fun tripleAsk(a: String, b: String, c: String) = "3画面は自動では作れません。${a}と${b}を2画面にして、${c}をポップアップで開きますか？"
        override val cancelled = "やめました"
        override val splitDone = "2画面にしました"
        override fun splitOther(wantStacked: Boolean, gotStacked: Boolean) =
            "2画面にしました。この画面の向きでは${if (wantStacked) "上下" else "左右"}に分けられないので、" +
                "${if (gotStacked) "上下" else "左右"}にしました"
        override val keptHiddenSplit = "前の分割画面はそのままにしました"
        override fun couldNotOpen(app: String) = "${app}を開けませんでした"
        override fun openedFullscreen(app: String) = "${app}を全画面で開きました"
        override val couldNotOpenAny = "開けませんでした"
        override val leftAsIs = "そのままにしました"
        override fun popupOpened(app: String) = "${app}をポップアップで開きました"
        override fun popupFailed(app: String) = "${app}はポップアップで開けませんでした"
        override fun popupMaximized(app: String) = "${app}を全画面にしました"
        override fun popupMaximizeFailed(app: String) = "${app}のポップアップを全画面にできませんでした"
        override val notSplit = "今は2画面ではありません"
        override val splitExited = "全画面に戻しました"
        override val splitExitFailed = "2画面を終われませんでした"

        override fun choiceForgotten(word: String) = "${word}はどのアプリを使うか、次にまた聞きます"
        override fun choiceNothing(word: String) = "${word}の選択は覚えていません"

        override fun startNavQuestion(place: String) = "${place}へのナビを開始しますか？"
        override fun changeDestQuestion(place: String) = "目的地を${place}に変更しますか？"
        override fun addStopQuestion(place: String) = "${place}を経由地に追加しますか？"
        override fun avoidQuestion(codes: String) =
            codes.map { when (it) { 'h' -> "高速道路"; 'f' -> "フェリー"; else -> "有料道路" } }.joinToString("と") + "を避けるルートにしますか？"
        override val startNavigationQuestion = "ナビを開始しますか？"
        override val stopNavigationQuestion = "ナビを終了しますか？"
        override fun pressQuestion(label: String) = "「$label」を押しますか？"
        override fun navStarted(place: String) = "${place}へのナビを開始しました"
        override val navNotStarted = "ナビを開始できませんでした"
        override val destUnknown = "目的地が分からないので、ルートを変えられません。目的地も一緒に言ってください"
        override val routeChanged = "ルートを変えました"
        override val navEnded = "ナビを終了しました"
        override val navEndNotFound = "ナビの終了ボタンが見つかりませんでした。手で終了してください"
        override val noMapsOnScreen = "マップが画面に出ていないので、ナビは始めません"
        override val navUnreadable = "ナビの画面から読み取れませんでした"
        override val drivingOnlyNav = "運転中はナビ以外の操作はしません"
        override fun etaFull(mins: String, arrival: String) = "あと${mins}、${arrival}に到着予定です"
        override fun etaArrival(arrival: String) = "${arrival}に到着予定です"
        override fun etaMinutes(mins: String) = "あと${mins}です"
        override fun remaining(distance: String) = "残りは${distance}です"
        override fun nextTurn(distance: String?, banner: String) = (if (distance != null) "${distance}先、" else "次は、") + banner
        override fun route(via: String) = "${via}のルートです"

        override val wifiConnected = "Wi-Fiはオンで、接続されています"
        override val wifiOnNotConnected = "Wi-Fiはオンですが、どこにも接続されていません"
        override val wifiOff = "Wi-Fiはオフです"
        override val bluetoothOn = "Bluetoothはオンです"
        override val bluetoothOff = "Bluetoothはオフです"
        override fun battery(level: Int, charging: Boolean) = "電池は${level}%" + if (charging) "、充電中です" else "です"
        override val internetWifi = "Wi-Fiでつながっています"
        override val internetMobile = "モバイルデータでつながっています"
        override val internetNone = "インターネットにつながっていません"
        override fun time(hour: Int, minute: Int) = "${hour}時${minute}分です"
        override fun date(month: Int, day: Int, weekday: Int) = "${month}月${day}日、${WEEK[(weekday - 1).mod(7)]}曜日です"
        private val WEEK = listOf("月", "火", "水", "木", "金", "土", "日")   // ISO: Monday = 1
        override fun volume(percent: Int) = "メディアの音量は${percent}%です"
        override val volumeMuted = "メディアの音量は0、消音です"
        override val ringerNormal = "マナーモードではありません。着信音が鳴ります"
        override val ringerVibrate = "マナーモード（バイブ）です"
        override val ringerSilent = "サイレントモードです"
        override fun onOff(name: String, on: Boolean) = "${name}は${if (on) "オン" else "オフ"}です"
        override val airplaneMode = "機内モード"
        override val mobileData = "モバイルデータ"
        override val location = "位置情報"
        override val doNotDisturb = "おやすみモード"
        override val statusUnknown = "端末の状態を読み取れませんでした"

        /** The page's Japanese label (SettingsPages.Page.label) + 「の設定を開きました」. */
        override fun settingsOpened(page: dev.contralto.core.mode.SettingsPages.Page) = page.label + "の設定を開きました"
        override fun settingsName(page: dev.contralto.core.mode.SettingsPages.Page) = page.label
        override val pageShown = "画面を表示しています"
        override val settingsNotAvailable = "その設定画面はこの端末では開けません"
        override val settingsPaneLost = "設定画面は開きましたが、分割画面が隠れてしまいました"
        override val settingsClosed = "設定画面を開きましたが、すぐに閉じてしまいました"
        override val loopStopped = "同じ操作を繰り返していたので止めました"
        override val tooManyBacks = "戻る操作が続いたので止めました"

        override val divByZero = "0では割れません"
        override fun arithResult(value: String, approx: Boolean) = (if (approx) "約" else "") + value + "です"
        override fun negative(abs: String) = "マイナス$abs"
    }

    object En : ModeMessages() {
        override val and = " and "
        override fun namedNotShown(apps: String) = "I don't see $apps on the screen, so I'll work in the background. Your screen stays as it is"
        override val mediaPlaying = "I won't touch what is playing; running in the background. Your screen stays as it is"
        override val keepScreen = "Leaving your screen as it is and running in the background"
        override val doneInBackground = "Done in the background"
        override val startedInBackground = "Working on it in the background"
        override val noHomeInPane = "The home screen can't be shown in one side of a split screen. To leave split screen, drag the divider in the middle to the edge"
        override val waitForKeyboard = "I'll continue when you're done with the keyboard"
        override val splitEnded = "Split screen ended, so I stopped"
        override fun splitNoPane(problem: String) = "Can't run this without using either side of the split screen: $problem"
        override fun cannotBackground(problem: String) = "Can't run this in the background: $problem"
        override val layoutNeedsScreen = "To change the window layout, ask again with ‘on screen’"
        override val showWhileSplit = "I can't choose which side of the split screen to show it on, or open it as a pop-up, yet. Go back to a single screen and ask again"
        override val resultShown = "Here it is"
        override val noResultToShow = "There is no background result to show"
        override val resultNotShown = "I couldn't bring the result to your screen"
        override val layoutChanged = "The split-screen layout changed. I'll leave restoring it to you, stop launching this way, and run in the background"
        override val noVirtualDisplay = "Couldn't create the background screen"
        override fun shizuku(status: String) = when (status) {
            "READY" -> "Shizuku: available"
            "NOT_RUNNING" -> "Shizuku is not running (start it in the Shizuku app)"
            "NO_PERMISSION" -> "Shizuku permission is missing (allow Contralto in Shizuku)"
            else -> "Shizuku is too old (v11 or later is needed)"
        }

        override val hiddenSplit = "An earlier split screen is still kept. End it and make a new one?"
        override val notSplittable = "This app doesn't support split screen. Open it full screen or as a pop-up?"
        override val noShizukuForLayout = "Shizuku isn't available, so I can't split the screen"
        override val keepProtected = "I'm keeping the protected app's screen as it is, so I won't change the layout"
        override fun appNotFound(name: String) = "I couldn't find an app called \"$name\""
        override fun tripleAsk(a: String, b: String, c: String) = "I can't make three panes automatically. Put $a and $b side by side and open $c as a pop-up?"
        override val cancelled = "OK, never mind"
        override val splitDone = "Split screen is ready"
        override fun splitOther(wantStacked: Boolean, gotStacked: Boolean) =
            "Split screen is ready. In this orientation it can't be ${if (wantStacked) "top and bottom" else "side by side"}, " +
                "so it is ${if (gotStacked) "top and bottom" else "side by side"}"
        override val keptHiddenSplit = "I left the earlier split screen as it is"
        override fun couldNotOpen(app: String) = "Couldn't open $app"
        override fun openedFullscreen(app: String) = "Opened $app full screen"
        override val couldNotOpenAny = "Couldn't open it"
        override val leftAsIs = "Left it as it is"
        override fun popupOpened(app: String) = "Opened $app as a pop-up"
        override fun popupFailed(app: String) = "Couldn't open $app as a pop-up"
        override fun popupMaximized(app: String) = "$app is full screen now"
        override fun popupMaximizeFailed(app: String) = "Couldn't make the $app pop-up full screen"
        override val notSplit = "The screen isn't split right now"
        override val splitExited = "Back to full screen"
        override val splitExitFailed = "Couldn't end split screen"

        override fun choiceForgotten(word: String) = "Next time I'll ask again which app to use for $word"
        override fun choiceNothing(word: String) = "I don't have a saved choice for $word"

        override fun startNavQuestion(place: String) = "Start navigation to $place?"
        override fun changeDestQuestion(place: String) = "Change the destination to $place?"
        override fun addStopQuestion(place: String) = "Add $place as a stop?"
        override fun avoidQuestion(codes: String) =
            "Take a route that avoids " + codes.map { when (it) { 'h' -> "highways"; 'f' -> "ferries"; else -> "tolls" } }.joinToString(" and ") + "?"
        override val startNavigationQuestion = "Start navigation?"
        override val stopNavigationQuestion = "End navigation?"
        override fun pressQuestion(label: String) = "Tap \"$label\"?"
        override fun navStarted(place: String) = "Started navigation to $place"
        override val navNotStarted = "Couldn't start navigation"
        override val destUnknown = "I don't know the destination, so I can't change the route. Please say the destination too"
        override val routeChanged = "Route changed"
        override val navEnded = "Navigation ended"
        override val navEndNotFound = "I couldn't find the button to end navigation. Please end it by hand"
        override val noMapsOnScreen = "Maps isn't on the screen, so I won't start navigation"
        override val navUnreadable = "I couldn't read that from the navigation screen"
        override val drivingOnlyNav = "While driving, Contralto only works with navigation"
        override fun etaFull(mins: String, arrival: String) = "$mins to go, arriving at $arrival"
        override fun etaArrival(arrival: String) = "Arriving at $arrival"
        override fun etaMinutes(mins: String) = "$mins to go"
        override fun remaining(distance: String) = "$distance to go"
        override fun nextTurn(distance: String?, banner: String) = (if (distance != null) "In $distance, " else "Next, ") + banner
        override fun route(via: String) = "The route is $via"

        override val wifiConnected = "Wi-Fi is on and connected"
        override val wifiOnNotConnected = "Wi-Fi is on but not connected to any network"
        override val wifiOff = "Wi-Fi is off"
        override val bluetoothOn = "Bluetooth is on"
        override val bluetoothOff = "Bluetooth is off"
        override fun battery(level: Int, charging: Boolean) = "Battery at $level%" + if (charging) ", charging" else ""
        override val internetWifi = "Connected through Wi-Fi"
        override val internetMobile = "Connected through mobile data"
        override val internetNone = "Not connected to the internet"
        override fun time(hour: Int, minute: Int) = "It's %d:%02d".format(hour, minute)
        override fun date(month: Int, day: Int, weekday: Int) =
            "${WEEK[(weekday - 1).mod(7)]}, ${MONTH[(month - 1).mod(12)]} $day"
        private val WEEK = listOf("Monday", "Tuesday", "Wednesday", "Thursday", "Friday", "Saturday", "Sunday")
        private val MONTH = listOf("January", "February", "March", "April", "May", "June", "July", "August", "September",
            "October", "November", "December")
        override fun volume(percent: Int) = "Media volume is $percent%"
        override val volumeMuted = "Media volume is 0, muted"
        override val ringerNormal = "The phone is not on silent. The ringer is on"
        override val ringerVibrate = "The phone is on vibrate"
        override val ringerSilent = "The phone is on silent"
        override fun onOff(name: String, on: Boolean) = "$name is ${if (on) "on" else "off"}"
        override val airplaneMode = "Airplane mode"
        override val mobileData = "Mobile data"
        override val location = "Location"
        override val doNotDisturb = "Do Not Disturb"
        override val statusUnknown = "I couldn't read the phone's status"

        override val pageShown = "Here is the screen"
        override fun settingsOpened(page: dev.contralto.core.mode.SettingsPages.Page) = "Opened the " + settingsName(page) + " settings"
        override fun settingsName(page: dev.contralto.core.mode.SettingsPages.Page) = when (page) {
            dev.contralto.core.mode.SettingsPages.Page.WIFI -> "Wi-Fi"
            dev.contralto.core.mode.SettingsPages.Page.BLUETOOTH -> "Bluetooth"
            dev.contralto.core.mode.SettingsPages.Page.LOCATION -> "location"
            dev.contralto.core.mode.SettingsPages.Page.DISPLAY -> "display"
            dev.contralto.core.mode.SettingsPages.Page.SOUND -> "sound"
            dev.contralto.core.mode.SettingsPages.Page.BATTERY -> "battery"
            dev.contralto.core.mode.SettingsPages.Page.NOTIFICATIONS -> "notification"
            dev.contralto.core.mode.SettingsPages.Page.APPS -> "app"
            dev.contralto.core.mode.SettingsPages.Page.STORAGE -> "storage"
            dev.contralto.core.mode.SettingsPages.Page.MOBILE_DATA -> "mobile network"
            dev.contralto.core.mode.SettingsPages.Page.AIRPLANE -> "airplane mode"
            dev.contralto.core.mode.SettingsPages.Page.DND -> "Do Not Disturb"
            dev.contralto.core.mode.SettingsPages.Page.DATE -> "date and time"
            dev.contralto.core.mode.SettingsPages.Page.LANGUAGE -> "language"
            dev.contralto.core.mode.SettingsPages.Page.KEYBOARD -> "keyboard"
            dev.contralto.core.mode.SettingsPages.Page.ACCESSIBILITY -> "accessibility"
            dev.contralto.core.mode.SettingsPages.Page.ABOUT_PHONE -> "about phone"
            dev.contralto.core.mode.SettingsPages.Page.TEXT_SIZE -> "text size"
            dev.contralto.core.mode.SettingsPages.Page.SECURITY -> "security"
            dev.contralto.core.mode.SettingsPages.Page.ACCOUNTS -> "account"
            dev.contralto.core.mode.SettingsPages.Page.PRINTING -> "printing"
        }
        override val settingsNotAvailable = "That settings screen can't be opened on this phone"
        override val settingsPaneLost = "The settings screen opened, but the split screen got hidden"
        override val settingsClosed = "The settings screen opened but closed again right away"
        override val loopStopped = "I stopped because I was repeating the same steps"
        override val tooManyBacks = "I stopped because I kept going back"

        override val divByZero = "You can't divide by zero"
        override fun arithResult(value: String, approx: Boolean) = (if (approx) "It's about " else "It's ") + value
        override fun negative(abs: String) = "minus $abs"
    }

    object Zh : ModeMessages() {
        override val and = "和"
        override fun namedNotShown(apps: String) = "${apps}不在当前屏幕上，所以在后台打开，屏幕保持不变"
        override val mediaPlaying = "不碰正在播放的画面，在后台执行，屏幕保持不变"
        override val keepScreen = "保持当前屏幕不变，在后台执行"
        override val doneInBackground = "已在后台完成"
        override val startedInBackground = "正在后台处理"
        override val noHomeInPane = "分屏的一侧不能显示主屏幕。要退出分屏，请把中间的分隔线拖到边缘"
        override val waitForKeyboard = "等你用完键盘再继续"
        override val splitEnded = "分屏已结束，所以停止了"
        override fun splitNoPane(problem: String) = "不使用分屏的任何一侧就无法执行：$problem"
        override fun cannotBackground(problem: String) = "无法在后台执行：$problem"
        override val layoutNeedsScreen = "要更改窗口布局，请以「在屏幕上」开头再说一次"
        override val showWhileSplit = "现在还不能选择显示在分屏的哪一侧，也不能用小窗打开。请先退出分屏再说一次"
        override val resultShown = "结果已显示在屏幕上"
        override val noResultToShow = "没有可以显示的后台结果"
        override val resultNotShown = "无法把结果显示在屏幕上"
        override val layoutChanged = "分屏的布局变了，请你自己恢复。不再用这种方式打开，改为在后台执行"
        override val noVirtualDisplay = "无法创建后台屏幕"
        override fun shizuku(status: String) = when (status) {
            "READY" -> "Shizuku：可用"
            "NOT_RUNNING" -> "Shizuku 没有运行（请在 Shizuku 应用中启动）"
            "NO_PERMISSION" -> "没有 Shizuku 权限（请允许 Contralto）"
            else -> "Shizuku 版本太旧（需要 v11 以上）"
        }

        override val hiddenSplit = "之前的分屏还在后台。要关闭它并新建分屏吗？"
        override val notSplittable = "这个应用不支持分屏。要全屏还是用小窗打开？"
        override val noShizukuForLayout = "无法使用 Shizuku，所以不能分屏"
        override val keepProtected = "受保护应用的画面保持不变，所以不改变分屏布局"
        override fun appNotFound(name: String) = "找不到名为“${name}”的应用"
        override fun tripleAsk(a: String, b: String, c: String) = "无法自动分成三屏。要把${a}和${b}分屏，再用小窗打开${c}吗？"
        override val cancelled = "好的，不做了"
        override val splitDone = "已分屏"
        override fun splitOther(wantStacked: Boolean, gotStacked: Boolean) =
            "已分屏。这个屏幕方向不能${if (wantStacked) "上下" else "左右"}分屏，所以改成了${if (gotStacked) "上下" else "左右"}分屏"
        override val keptHiddenSplit = "之前的分屏保持不变"
        override fun couldNotOpen(app: String) = "无法打开$app"
        override fun openedFullscreen(app: String) = "已全屏打开$app"
        override val couldNotOpenAny = "无法打开"
        override val leftAsIs = "保持不变"
        override fun popupOpened(app: String) = "已用小窗打开$app"
        override fun popupFailed(app: String) = "无法用小窗打开$app"
        override fun popupMaximized(app: String) = "已将${app}全屏"
        override fun popupMaximizeFailed(app: String) = "无法将${app}的小窗全屏"
        override val notSplit = "现在不是分屏"
        override val splitExited = "已恢复全屏"
        override val splitExitFailed = "无法退出分屏"

        override fun choiceForgotten(word: String) = "下次会再问你${word}用哪个应用"
        override fun choiceNothing(word: String) = "没有记住${word}的选择"

        override fun startNavQuestion(place: String) = "要开始导航到${place}吗？"
        override fun changeDestQuestion(place: String) = "要把目的地改为${place}吗？"
        override fun addStopQuestion(place: String) = "要把${place}添加为途经点吗？"
        override fun avoidQuestion(codes: String) =
            "要改为避开" + codes.map { when (it) { 'h' -> "高速公路"; 'f' -> "轮渡"; else -> "收费道路" } }.joinToString("和") + "的路线吗？"
        override val startNavigationQuestion = "要开始导航吗？"
        override val stopNavigationQuestion = "要结束导航吗？"
        override fun pressQuestion(label: String) = "要点“$label”吗？"
        override fun navStarted(place: String) = "已开始导航到$place"
        override val navNotStarted = "无法开始导航"
        override val destUnknown = "不知道目的地，所以无法更改路线。请连目的地一起说"
        override val routeChanged = "已更改路线"
        override val navEnded = "已结束导航"
        override val navEndNotFound = "找不到结束导航的按钮，请手动结束"
        override val noMapsOnScreen = "地图不在屏幕上，所以不开始导航"
        override val navUnreadable = "无法从导航画面读取"
        override val drivingOnlyNav = "驾驶时只操作导航"
        override fun etaFull(mins: String, arrival: String) = "还要$mins，预计${arrival}到达"
        override fun etaArrival(arrival: String) = "预计${arrival}到达"
        override fun etaMinutes(mins: String) = "还要$mins"
        override fun remaining(distance: String) = "还剩$distance"
        override fun nextTurn(distance: String?, banner: String) = (if (distance != null) "${distance}后，" else "接下来，") + banner
        override fun route(via: String) = "路线是$via"

        override val wifiConnected = "Wi-Fi 已打开，并且已连接"
        override val wifiOnNotConnected = "Wi-Fi 已打开，但没有连接任何网络"
        override val wifiOff = "Wi-Fi 已关闭"
        override val bluetoothOn = "蓝牙已打开"
        override val bluetoothOff = "蓝牙已关闭"
        override fun battery(level: Int, charging: Boolean) = "电量$level%" + if (charging) "，正在充电" else ""
        override val internetWifi = "已通过 Wi-Fi 连接"
        override val internetMobile = "已通过移动数据连接"
        override val internetNone = "没有连接到互联网"
        override fun time(hour: Int, minute: Int) = "现在是${hour}点${minute}分"
        override fun date(month: Int, day: Int, weekday: Int) = "今天是${month}月${day}日，星期${WEEK[(weekday - 1).mod(7)]}"
        private val WEEK = listOf("一", "二", "三", "四", "五", "六", "日")
        override fun volume(percent: Int) = "媒体音量是$percent%"
        override val volumeMuted = "媒体音量是0，已静音"
        override val ringerNormal = "不是静音模式，来电会响铃"
        override val ringerVibrate = "现在是振动模式"
        override val ringerSilent = "现在是静音模式"
        override fun onOff(name: String, on: Boolean) = "${name}已${if (on) "打开" else "关闭"}"
        override val airplaneMode = "飞行模式"
        override val mobileData = "移动数据"
        override val location = "定位"
        override val doNotDisturb = "勿扰模式"
        override val statusUnknown = "无法读取手机的状态"

        override val pageShown = "已显示该页面"
        override fun settingsOpened(page: dev.contralto.core.mode.SettingsPages.Page) = "已打开" + settingsName(page) + "设置"
        override fun settingsName(page: dev.contralto.core.mode.SettingsPages.Page) = when (page) {
            dev.contralto.core.mode.SettingsPages.Page.WIFI -> "WLAN"
            dev.contralto.core.mode.SettingsPages.Page.BLUETOOTH -> "蓝牙"
            dev.contralto.core.mode.SettingsPages.Page.LOCATION -> "定位"
            dev.contralto.core.mode.SettingsPages.Page.DISPLAY -> "显示"
            dev.contralto.core.mode.SettingsPages.Page.SOUND -> "声音"
            dev.contralto.core.mode.SettingsPages.Page.BATTERY -> "电池"
            dev.contralto.core.mode.SettingsPages.Page.NOTIFICATIONS -> "通知"
            dev.contralto.core.mode.SettingsPages.Page.APPS -> "应用"
            dev.contralto.core.mode.SettingsPages.Page.STORAGE -> "存储"
            dev.contralto.core.mode.SettingsPages.Page.MOBILE_DATA -> "移动网络"
            dev.contralto.core.mode.SettingsPages.Page.AIRPLANE -> "飞行模式"
            dev.contralto.core.mode.SettingsPages.Page.DND -> "勿扰模式"
            dev.contralto.core.mode.SettingsPages.Page.DATE -> "日期和时间"
            dev.contralto.core.mode.SettingsPages.Page.LANGUAGE -> "语言"
            dev.contralto.core.mode.SettingsPages.Page.KEYBOARD -> "键盘"
            dev.contralto.core.mode.SettingsPages.Page.ACCESSIBILITY -> "无障碍"
            dev.contralto.core.mode.SettingsPages.Page.ABOUT_PHONE -> "关于手机"
            dev.contralto.core.mode.SettingsPages.Page.TEXT_SIZE -> "字体大小"
            dev.contralto.core.mode.SettingsPages.Page.SECURITY -> "安全"
            dev.contralto.core.mode.SettingsPages.Page.ACCOUNTS -> "账户"
            dev.contralto.core.mode.SettingsPages.Page.PRINTING -> "打印"
        }
        override val settingsNotAvailable = "这台手机无法打开那个设置页面"
        override val settingsPaneLost = "设置页面已打开，但分屏被挡住了"
        override val settingsClosed = "设置页面打开后马上又关闭了"
        override val loopStopped = "一直在重复同样的操作，所以停止了"
        override val tooManyBacks = "连续返回了好几次，所以停止了"

        override val divByZero = "不能除以0"
        override fun arithResult(value: String, approx: Boolean) = (if (approx) "约等于" else "等于") + value
        override fun negative(abs: String) = "负$abs"
    }

    companion object {
        fun of(lang: Lang): ModeMessages = when (lang) {
            Lang.JA -> Ja
            Lang.EN -> En
            Lang.ZH -> Zh
        }
    }
}
