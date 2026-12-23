package dev.contralto.core.i18n

import dev.contralto.core.chatgpt.PlanTrouble

/**
 * Everything Contralto says or shows about a command, in the language of that command.
 *
 * A code-level table, not Android string resources, on purpose: a reply follows the language the user just spoke
 * (a Japanese phone whose owner says "open settings" hears English), while Android resources follow the device /
 * app locale; and the orchestrator that speaks these is unit-tested on the JVM, where resources do not exist.
 * The settings screen, which belongs to no command, uses Android resources (app/src/main/res/values*).
 *
 * [Ja] is the reference: its strings are exactly the ones Contralto has always used.
 */
sealed class Messages {
    abstract val notHeard: String
    abstract val internalError: String
    abstract val stopped: String
    abstract fun error(kind: String?): String
    abstract val calculated: String
    abstract fun answerIs(value: String): String
    abstract val calcMismatch: String
    abstract val done: String
    abstract fun execFailed(action: String?): String
    abstract fun blockedForSafety(reason: String): String
    /** A [dev.contralto.core.Verdict] reason (an English code for logs) in words of this language. */
    fun safetyReason(reason: String): String = describe(SafetyReasons.parse(reason))
    protected abstract fun describe(kind: SafetyReasons.Kind): String
    abstract fun noConfirmChannel(reason: String): String
    abstract fun confirmQuestion(reason: String): String
    abstract val declined: String
    abstract val cancelled: String
    abstract val whichAppUnclear: String
    abstract val noBrain: String
    abstract val secureScreen: String
    abstract val readDone: String
    abstract val typed: String
    abstract val answered: String
    abstract fun maxSteps(n: Int): String
    abstract val brainUnreachable: String
    /** Only the on-device brain is set up and memory is low (MemoryGuard). */
    abstract val brainSkippedMemory: String
    /** Spoken at most once per 5 minutes when the on-device brain is skipped for memory. */
    abstract val memorySkipNote: String
    /** Only the on-device brain is left and the phone is hot (thermal status SEVERE or above). */
    abstract val brainSkippedHot: String
    /** Spoken at most once per 5 minutes when the on-device brain is skipped for heat. */
    abstract val hotSkipNote: String
    /** Said once when the on-device brain starts loading for a request (it takes a few seconds). */
    abstract val onDevicePreparing: String
    /** The AI server is unreachable and the on-device brain was skipped for memory. */
    abstract val brainUnreachableLowMemory: String
    /** The AI server is unreachable and the on-device brain was skipped because the phone is hot. */
    abstract val brainUnreachableHot: String
    /** ChatGPT did not answer ([t] says why) and the AI server ([onPhone]: the model on this phone) does now. */
    abstract fun chatGptToOther(t: PlanTrouble, onPhone: Boolean): String
    /** ChatGPT did not answer and there is no other brain. */
    abstract fun chatGptAlone(t: PlanTrouble): String
    /** ChatGPT answers again. */
    abstract val chatGptAgain: String
    /** Floating button / tile without RECORD_AUDIO. */
    abstract val noMicPermission: String
    /** Floating button / tile: the phone has no on-device speech model for [lang]. */
    abstract fun noSpeechModel(lang: Lang): String
    abstract val stuck: String
    abstract val goalFailed: String
    abstract val toggleRefused: String
    /** The phone is locked (or its screen is off): a command that needs the screen waits for the unlock. */
    abstract val unlockToContinue: String
    /** A command made no progress for a long time and was abandoned (watchdog). */
    abstract val timedOut: String
    /** Appended to a yes/no question. */
    abstract val answerYesNo: String
    /** Said when the answer to "which app?" was not understood. */
    abstract val answerByNumber: String
    /** The recognizer has no on-device model for [wanted]; Contralto listens in [used] instead. */
    abstract fun recognizerFallback(wanted: Lang, used: Lang): String
    /** No offline voice for [lang]: Contralto speaks with another installed voice (or only shows the text). */
    abstract fun voiceFallback(lang: Lang): String
    /** Spoken name of a remembered value ("model" → モデル名); null when there is none. */
    protected abstract val keyNames: Map<String, String>
    protected abstract fun readBack(name: String, value: String, unverified: Boolean): String

    /** 「モデル名は SM-F956Q。これを使います」 (a long value is cut for speech). */
    fun readBackText(key: String, value: String, unverified: Boolean = false): String {
        val k = keyNames[key.lowercase()] ?: keyNames[key.lowercase().substringBefore('_')] ?: key
        val v = value.trim().let { if (it.length > READ_BACK_MAX) it.take(READ_BACK_MAX) + "…" else it }
        return readBack(k, v, unverified)
    }

    /** The name of [lang] in this language (for the fallback notes). */
    abstract fun langName(lang: Lang): String

    object Ja : Messages() {
        override val notHeard = "何をするか聞き取れませんでした"
        override val internalError = "内部エラー"
        override val stopped = "中止しました"
        override fun error(kind: String?) = "エラー: $kind"
        override val calculated = "計算しました"
        override fun answerIs(value: String) = "答えは${value}です"
        override val calcMismatch = "表示が計算と合いません"
        override val done = "完了"
        override fun execFailed(action: String?) = "$action 失敗"
        override fun blockedForSafety(reason: String) = "安全のため実行しません。$reason"
        override fun describe(kind: SafetyReasons.Kind) = when (kind) {
            SafetyReasons.Kind.BlockedApp -> "銀行・決済・認証のアプリは操作しません"
            SafetyReasons.Kind.UrlScheme -> "http と https 以外のアドレスは開きません"
            SafetyReasons.Kind.SecureScreen -> "保護された画面では、戻る・ホーム以外の操作をしません"
            SafetyReasons.Kind.NodeGone -> "押す対象が画面から消えました"
            SafetyReasons.Kind.Submit -> "検索欄・アドレス欄以外で確定（エンター）します"
            is SafetyReasons.Kind.Purchase -> "「${kind.word}」は購入・支払いのボタンです"
            is SafetyReasons.Kind.Send -> "「${kind.word}」を押すと送信・投稿になります"
            is SafetyReasons.Kind.Save -> "「${kind.word}」を押すと保存されます"
            is SafetyReasons.Kind.Delete -> "「${kind.word}」の操作です。元に戻せないことがあります"
            is SafetyReasons.Kind.Commit -> "「${kind.word}」を押すと、予約や申し込みになることがあります"
            SafetyReasons.Kind.Harness -> "テスト用のアプリ以外は操作しません"
            is SafetyReasons.Kind.Worded -> kind.text
            SafetyReasons.Kind.Other -> "安全上の理由です"
        }
        override fun noConfirmChannel(reason: String) = "確認手段がないため実行しません: $reason"
        override fun confirmQuestion(reason: String) = "${reason}。実行しますか？"
        override val declined = "取り消しました"
        override val cancelled = "やめました"
        override val whichAppUnclear = "どのアプリか分からなかったので、開きませんでした"
        override val noBrain = "AI サーバーが設定されていません"
        override val secureScreen = "保護された画面なので読み取りません"
        override val readDone = "読み取りました"
        override val typed = "入力しました"
        override val answered = "回答しました"
        override fun maxSteps(n: Int) = "$n 手で終わりませんでした"
        override val brainUnreachable = "AIサーバーに接続できません"
        override val brainSkippedMemory = "メモリが少ないのでAIを使えません。簡単な操作だけできます"
        override val memorySkipNote = "メモリが少ないので端末内のAIは使いません"
        override val brainSkippedHot = "端末が熱いのでAIを使えません。簡単な操作だけできます"
        override val hotSkipNote = "端末が熱いので端末内のAIは使いません"
        override val onDevicePreparing = "端末内のAIを準備しています"
        override val brainUnreachableLowMemory = "AIサーバーにつながらず、メモリも足りないので端末内のAIも使えません。簡単な操作だけできます"
        override val brainUnreachableHot = "AIサーバーにつながらず、端末が熱いので端末内のAIも使えません。簡単な操作だけできます"
        private fun chatGpt(t: PlanTrouble) = when (t) {
            PlanTrouble.LIMIT -> "ChatGPTの利用上限に達しました"
            PlanTrouble.BLOCKED -> "このアカウントではChatGPTのプランを使えません"
            PlanTrouble.OUTAGE -> "ChatGPTにつながりません"
            PlanTrouble.TIMEOUT -> "ChatGPTの答えが遅すぎました"
            PlanTrouble.SIGN_IN -> "ChatGPTにサインインしていません"
            PlanTrouble.REJECTED -> "ChatGPTがこの頼み方を受け付けませんでした"
            PlanTrouble.PRIVATE -> "この画面はOpenAIに送りません"
        }
        override fun chatGptToOther(t: PlanTrouble, onPhone: Boolean) = chatGpt(t) + if (onPhone) "。端末内のAIを使います" else "。AIサーバーを使います"
        override fun chatGptAlone(t: PlanTrouble) = chatGpt(t) + "。簡単な操作だけできます"
        override val chatGptAgain = "またChatGPTを使います"
        override val noMicPermission = "マイクの許可がないので聞き取れません"
        override fun noSpeechModel(lang: Lang) = "${langName(lang)}の聞き取り用データが端末にありません。設定の「言語」からダウンロードできます"
        override val stuck = "同じ操作の繰り返しになったので止めました"
        override val goalFailed = "途中の手順がうまくいかなかったので止めました"
        override val toggleRefused = "設定を変える操作になるので止めました"
        override val unlockToContinue = "ロックを解除してください。解除したら続けます"
        override val timedOut = "時間がかかりすぎたので止めました"
        override val answerYesNo = " はい、か、いいえ、で答えてください。"
        override val answerByNumber = "番号で答えてください。"
        override fun recognizerFallback(wanted: Lang, used: Lang) =
            "${langName(wanted)}の音声認識モデルが端末にありません。${langName(used)}で聞き取ります"
        override fun voiceFallback(lang: Lang) = "${langName(lang)}の音声が端末にありません。画面の文字で確認してください"
        override val keyNames = mapOf(
            "model" to "モデル名", "date" to "日付", "time" to "時刻", "title" to "タイトル", "place" to "場所",
            "name" to "名前", "number" to "数", "price" to "値段", "address" to "住所", "version" to "バージョン",
            "result" to "結果", "answer" to "答え", "url" to "URL",
        )
        override fun readBack(name: String, value: String, unverified: Boolean) =
            if (unverified) "${name}は ${value}。画面と一致を確認できていませんが、これを使います" else "${name}は ${value}。これを使います"
        override fun langName(lang: Lang) = when (lang) { Lang.JA -> "日本語"; Lang.EN -> "英語"; Lang.ZH -> "中国語" }
    }

    object En : Messages() {
        override val notHeard = "I didn't catch what to do"
        override val internalError = "Internal error"
        override val stopped = "Stopped"
        override fun error(kind: String?) = "Error: $kind"
        override val calculated = "Calculated"
        override fun answerIs(value: String) = "The answer is $value"
        override val calcMismatch = "The display doesn't match the calculation"
        override val done = "Done"
        override fun execFailed(action: String?) = "$action failed"
        override fun blockedForSafety(reason: String) = "Not doing that, for safety. $reason"
        override fun describe(kind: SafetyReasons.Kind) = when (kind) {
            SafetyReasons.Kind.BlockedApp -> "Contralto does not operate banking, payment or authentication apps"
            SafetyReasons.Kind.UrlScheme -> "Only http and https addresses can be opened"
            SafetyReasons.Kind.SecureScreen -> "On a protected screen, only Back and Home are allowed"
            SafetyReasons.Kind.NodeGone -> "What I was about to tap is no longer on the screen"
            SafetyReasons.Kind.Submit -> "This would press Enter outside a search or address field"
            is SafetyReasons.Kind.Purchase -> "\"${kind.word}\" is a purchase or payment button"
            is SafetyReasons.Kind.Send -> "Tapping \"${kind.word}\" sends or posts something"
            is SafetyReasons.Kind.Save -> "Tapping \"${kind.word}\" saves something"
            is SafetyReasons.Kind.Delete -> "This is a \"${kind.word}\" action and may not be undoable"
            is SafetyReasons.Kind.Commit -> "Tapping \"${kind.word}\" may make a booking or sign you up"
            SafetyReasons.Kind.Harness -> "Only the test apps can be used"
            is SafetyReasons.Kind.Worded -> kind.text
            SafetyReasons.Kind.Other -> "It is not safe"
        }
        override fun noConfirmChannel(reason: String) = "Not doing that: there is no way to confirm. $reason"
        override fun confirmQuestion(reason: String) = "$reason. Go ahead?"
        override val declined = "Cancelled"
        override val cancelled = "OK, never mind"
        override val whichAppUnclear = "I couldn't tell which app you meant, so I didn't open one"
        override val noBrain = "No AI server is set up"
        override val secureScreen = "This screen is protected, so I won't read it"
        override val readDone = "Read it"
        override val typed = "Typed it"
        override val answered = "Answered"
        override fun maxSteps(n: Int) = "Not finished after $n steps"
        override val brainUnreachable = "Can't reach the AI server"
        override val brainSkippedMemory = "Memory is low, so the AI can't be used. Only simple commands work now"
        override val memorySkipNote = "Memory is low, so the on-phone AI is not used"
        override val brainSkippedHot = "The phone is hot, so the AI can't be used. Only simple commands work now"
        override val hotSkipNote = "The phone is hot, so the on-phone AI is not used"
        override val onDevicePreparing = "Getting the on-phone AI ready"
        override val brainUnreachableLowMemory = "Can't reach the AI server, and memory is too low for the on-phone AI. Only simple commands work now"
        override val brainUnreachableHot = "Can't reach the AI server, and the phone is too hot for the on-phone AI. Only simple commands work now"
        private fun chatGpt(t: PlanTrouble) = when (t) {
            PlanTrouble.LIMIT -> "Your ChatGPT usage limit is reached"
            PlanTrouble.BLOCKED -> "This account can't use its ChatGPT plan here"
            PlanTrouble.OUTAGE -> "Can't reach ChatGPT"
            PlanTrouble.TIMEOUT -> "ChatGPT took too long"
            PlanTrouble.SIGN_IN -> "You are not signed in to ChatGPT"
            PlanTrouble.REJECTED -> "ChatGPT did not accept the request"
            PlanTrouble.PRIVATE -> "This screen is not sent to OpenAI"
        }
        override fun chatGptToOther(t: PlanTrouble, onPhone: Boolean) = chatGpt(t) + if (onPhone) ". Using the AI on this phone" else ". Using the AI server"
        override fun chatGptAlone(t: PlanTrouble) = chatGpt(t) + ". Only simple commands work now"
        override val chatGptAgain = "Using ChatGPT again"
        override val noMicPermission = "No microphone permission, so I can't listen"
        override fun noSpeechModel(lang: Lang) = "This phone has no ${langName(lang)} speech data yet. You can download it in Settings, under Language"
        override val stuck = "Stopped: I was repeating the same step"
        override val goalFailed = "Stopped: a step along the way didn't work"
        override val toggleRefused = "Stopped: that would change a setting"
        override val unlockToContinue = "Please unlock your phone. I'll continue after you unlock it."
        override val timedOut = "Stopped: it was taking too long"
        override val answerYesNo = " Please answer yes or no."
        override val answerByNumber = "Please answer with a number."
        override fun recognizerFallback(wanted: Lang, used: Lang) =
            "There is no on-device ${langName(wanted)} speech model, so I'm listening in ${langName(used)}"
        override fun voiceFallback(lang: Lang) = "There is no ${langName(lang)} voice on this phone. Please read the text on screen"
        override val keyNames = mapOf(
            "model" to "the model name", "date" to "the date", "time" to "the time", "title" to "the title",
            "place" to "the place", "name" to "the name", "number" to "the number", "price" to "the price",
            "address" to "the address", "version" to "the version", "result" to "the result", "answer" to "the answer",
            "url" to "the URL",
        )
        override fun readBack(name: String, value: String, unverified: Boolean) =
            if (unverified) "${name.replaceFirstChar { it.uppercase() }} is $value. I couldn't confirm it on screen, but I'll use it"
            else "${name.replaceFirstChar { it.uppercase() }} is $value. Using it"
        override fun langName(lang: Lang) = when (lang) { Lang.JA -> "Japanese"; Lang.EN -> "English"; Lang.ZH -> "Chinese" }
    }

    object Zh : Messages() {
        override val notHeard = "没听清要做什么"
        override val internalError = "内部错误"
        override val stopped = "已停止"
        override fun error(kind: String?) = "错误：$kind"
        override val calculated = "已计算"
        override fun answerIs(value: String) = "答案是$value"
        override val calcMismatch = "显示结果与计算不符"
        override val done = "完成"
        override fun execFailed(action: String?) = "$action 失败"
        override fun blockedForSafety(reason: String) = "为了安全，不执行。$reason"
        override fun describe(kind: SafetyReasons.Kind) = when (kind) {
            SafetyReasons.Kind.BlockedApp -> "Contralto 不操作银行、支付和身份验证类应用"
            SafetyReasons.Kind.UrlScheme -> "只能打开 http 和 https 地址"
            SafetyReasons.Kind.SecureScreen -> "在受保护的画面上，只能返回或回到主屏幕"
            SafetyReasons.Kind.NodeGone -> "要点的内容已经不在屏幕上了"
            SafetyReasons.Kind.Submit -> "这会在搜索框或地址栏以外按回车"
            is SafetyReasons.Kind.Purchase -> "“${kind.word}”是购买或付款按钮"
            is SafetyReasons.Kind.Send -> "点“${kind.word}”会发送或发布内容"
            is SafetyReasons.Kind.Save -> "点“${kind.word}”会保存内容"
            is SafetyReasons.Kind.Delete -> "这是“${kind.word}”操作，可能无法恢复"
            is SafetyReasons.Kind.Commit -> "点“${kind.word}”可能会完成预订或申请"
            SafetyReasons.Kind.Harness -> "只能使用测试用的应用"
            is SafetyReasons.Kind.Worded -> kind.text
            SafetyReasons.Kind.Other -> "出于安全考虑"
        }
        override fun noConfirmChannel(reason: String) = "无法确认，因此不执行：$reason"
        override fun confirmQuestion(reason: String) = "${reason}。要执行吗？"
        override val declined = "已取消"
        override val cancelled = "好的，不做了"
        override val whichAppUnclear = "不确定是哪个应用，所以没有打开"
        override val noBrain = "没有设置 AI 服务器"
        override val secureScreen = "这是受保护的画面，不会读取"
        override val readDone = "已读取"
        override val typed = "已输入"
        override val answered = "已回答"
        override fun maxSteps(n: Int) = "$n 步内没有完成"
        override val brainUnreachable = "无法连接 AI 服务器"
        override val brainSkippedMemory = "内存不足，无法使用 AI，现在只能执行简单的操作"
        override val memorySkipNote = "内存不足，不使用手机上的 AI"
        override val brainSkippedHot = "手机温度过高，无法使用 AI，现在只能执行简单的操作"
        override val hotSkipNote = "手机温度过高，不使用手机上的 AI"
        override val onDevicePreparing = "正在准备手机上的 AI"
        override val brainUnreachableLowMemory = "无法连接 AI 服务器，内存也不足，无法使用手机上的 AI。现在只能执行简单的操作"
        override val brainUnreachableHot = "无法连接 AI 服务器，手机温度也过高，无法使用手机上的 AI。现在只能执行简单的操作"
        private fun chatGpt(t: PlanTrouble) = when (t) {
            PlanTrouble.LIMIT -> "ChatGPT 已达到使用上限"
            PlanTrouble.BLOCKED -> "此账号无法在这里使用 ChatGPT 套餐"
            PlanTrouble.OUTAGE -> "无法连接 ChatGPT"
            PlanTrouble.TIMEOUT -> "ChatGPT 响应太慢"
            PlanTrouble.SIGN_IN -> "尚未登录 ChatGPT"
            PlanTrouble.REJECTED -> "ChatGPT 没有接受这个请求"
            PlanTrouble.PRIVATE -> "这个画面不会发送给 OpenAI"
        }
        override fun chatGptToOther(t: PlanTrouble, onPhone: Boolean) = chatGpt(t) + if (onPhone) "。改用手机上的 AI" else "。改用 AI 服务器"
        override fun chatGptAlone(t: PlanTrouble) = chatGpt(t) + "。现在只能执行简单的操作"
        override val chatGptAgain = "重新使用 ChatGPT"
        override val noMicPermission = "没有麦克风权限，无法听取"
        override fun noSpeechModel(lang: Lang) = "手机上还没有${langName(lang)}的语音识别数据，可以在设置的“语言”中下载"
        override val stuck = "一直在重复同一个操作，已停止"
        override val goalFailed = "中间的步骤没有成功，已停止"
        override val toggleRefused = "这会更改设置，已停止"
        override val unlockToContinue = "请解锁手机，解锁后我会继续。"
        override val timedOut = "用时太久，已停止"
        override val answerYesNo = " 请回答是或不是。"
        override val answerByNumber = "请用数字回答。"
        override fun recognizerFallback(wanted: Lang, used: Lang) = "手机上没有${langName(wanted)}语音识别模型，改用${langName(used)}识别"
        override fun voiceFallback(lang: Lang) = "手机上没有${langName(lang)}语音，请查看屏幕上的文字"
        override val keyNames = mapOf(
            "model" to "型号", "date" to "日期", "time" to "时间", "title" to "标题", "place" to "地点", "name" to "名字",
            "number" to "数字", "price" to "价格", "address" to "地址", "version" to "版本", "result" to "结果",
            "answer" to "答案", "url" to "网址",
        )
        override fun readBack(name: String, value: String, unverified: Boolean) =
            if (unverified) "${name}是 ${value}。没能在屏幕上确认，但会使用它" else "${name}是 ${value}。将使用它"
        override fun langName(lang: Lang) = when (lang) { Lang.JA -> "日语"; Lang.EN -> "英语"; Lang.ZH -> "中文" }
    }

    companion object {
        const val READ_BACK_MAX = 60

        fun of(lang: Lang): Messages = when (lang) {
            Lang.JA -> Ja
            Lang.EN -> En
            Lang.ZH -> Zh
        }
    }
}
