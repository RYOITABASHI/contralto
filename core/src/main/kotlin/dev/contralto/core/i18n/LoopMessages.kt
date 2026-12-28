package dev.contralto.core.i18n

/** What Contralto itself says around a task a model works on: sending, checked results, questions. In the command's language. */
sealed class LoopMessages {
    /** States the recipient and the whole text, as read from the screen. */
    abstract fun sendQuestion(to: String, text: String, group: Boolean): String
    /** [texts]: what stands in the fields of the form. */
    fun formQuestion(texts: List<String>): String = formQuestion(texts.joinToString(", ").let { if (it.length > 200) it.take(200) + "…" else it })
    protected abstract fun formQuestion(text: String): String
    abstract fun sent(to: String): String
    abstract val sendChanged: String
    abstract val sendUnsure: String
    abstract val notSent: String
    abstract val doneUnproven: String
    abstract val answerUnproven: String
    abstract fun fromKnowledge(text: String): String
    abstract val noReply: String
    abstract val otherWay: String

    data object Ja : LoopMessages() {
        override fun sendQuestion(to: String, text: String, group: Boolean) = "${if (group) "グループ" else ""}「$to」に、「$text」と送ります。送信しますか？"
        override fun formQuestion(text: String) = "フォームを${if (text.isEmpty()) "" else "「$text」の内容で"}送信します。送信していいですか？"
        override fun sent(to: String) = "「$to」に送りました"
        override val sendChanged = "確認のあとで画面が変わったので、送っていません"
        override val sendUnsure = "送信ボタンを押しましたが、送れたか確認できませんでした。画面を見てください"
        override val notSent = "相手か文面を確かめられなかったので、送っていません"
        override val doneUnproven = "操作はしましたが、できたかどうかを画面で確かめられませんでした"
        override val answerUnproven = "画面で確かめられる答えが見つかりませんでした"
        override fun fromKnowledge(text: String) = "画面では確かめられていませんが、$text"
        override val noReply = "答えが聞き取れなかったので、止めました"
        override val otherWay = "別の方法を試します"
    }

    data object En : LoopMessages() {
        override fun sendQuestion(to: String, text: String, group: Boolean) = "To ${if (group) "the group " else ""}\"$to\": \"$text\". Send it?"
        override fun formQuestion(text: String) = "The form will be submitted${if (text.isEmpty()) "" else " with \"$text\""}. Submit it?"
        override fun sent(to: String) = "Sent to \"$to\""
        override val sendChanged = "Not sent: the screen changed after you confirmed"
        override val sendUnsure = "I pressed send but could not check that it went out. Please look at the screen"
        override val notSent = "Not sent: I could not verify the recipient or the text"
        override val doneUnproven = "I did the steps but could not confirm the result on the screen"
        override val answerUnproven = "I found no answer that I could verify on a screen"
        override fun fromKnowledge(text: String) = "Not checked on a screen: $text"
        override val noReply = "Stopped: I did not hear an answer"
        override val otherWay = "Trying another way"
    }

    data object Zh : LoopMessages() {
        override fun sendQuestion(to: String, text: String, group: Boolean) = "给${if (group) "群聊" else ""}“$to”发送：“$text”。要发送吗？"
        override fun formQuestion(text: String) = "将提交表单${if (text.isEmpty()) "" else "，内容是“$text”"}。要提交吗？"
        override fun sent(to: String) = "已发送给“$to”"
        override val sendChanged = "确认之后画面变了，没有发送"
        override val sendUnsure = "已按下发送，但无法确认是否发出，请看一下屏幕"
        override val notSent = "无法核对收件人或内容，没有发送"
        override val doneUnproven = "操作已执行，但无法在屏幕上确认结果"
        override val answerUnproven = "没有找到能在屏幕上核实的答案"
        override fun fromKnowledge(text: String) = "未在屏幕上核实：$text"
        override val noReply = "没有听到回答，已停止"
        override val otherWay = "换一种方法试试"
    }

    companion object {
        fun of(lang: Lang): LoopMessages = when (lang) { Lang.JA -> Ja; Lang.EN -> En; Lang.ZH -> Zh }
    }
}
