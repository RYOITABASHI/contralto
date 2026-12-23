package dev.contralto.core.brain

import dev.contralto.core.mode.SettingsPages.Page
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Chooses which settings page fits a command that code already found to be a request to see one
 * ([dev.contralto.core.mode.SettingsAsk.enters]). Null: none, or no usable answer.
 */
interface PageChooser {
    suspend fun choosePage(command: String): Page?

    /** The same choice, and whether the user wants to be told something that has to be read there. A small model is not asked that. */
    suspend fun choosePageFor(command: String): PageChoice? = choosePage(command)?.let { PageChoice(it) }
}

/** [tell]: seeing [page] is not enough, the command asks for a fact that stands on it or behind one of its rows. */
data class PageChoice(val page: Page, val tell: Boolean = false)

/**
 * One text-only, schema-constrained question: the command in, one key out. The model never names an intent, a package or
 * an address; anything but an exact key of [Page] is no answer. Whether the command is such a request is not its
 * decision: an 8B model said NONE correctly for only 4 of 22 phrases that were none (2026-12-20).
 */
object PagePrompt {
    const val NONE = "NONE"

    private val SEES: Map<Page, String> = mapOf(
        Page.WIFI to "Wi-Fi。無線ネットワークを選ぶ、つながり具合を見る",
        Page.BLUETOOTH to "Bluetooth。イヤホンや車など近くの機器とつなぐ",
        Page.LOCATION to "位置情報。現在地を使うアプリを見る",
        Page.DISPLAY to "ディスプレイ。明るさ、ダークモード、画面が消えるまでの時間、動きのなめらかさ",
        Page.TEXT_SIZE to "文字サイズ。文字や表示の大きさ、太さ",
        Page.SOUND to "サウンド。音量、着信音、通知の音、振動",
        Page.BATTERY to "バッテリー。残量、電池の減り方、電池を使っているアプリ、省電力",
        Page.NOTIFICATIONS to "通知。どのアプリが通知を出すか",
        Page.APPS to "アプリ。入っているアプリの一覧、削除、標準で使うアプリ",
        Page.STORAGE to "ストレージ。空き容量、何が場所を取っているか",
        Page.MOBILE_DATA to "モバイルネットワーク。SIM、携帯の電波、海外での通信",
        Page.AIRPLANE to "機内モード。すべての通信を止める",
        Page.DND to "おやすみモード。決めた時間に音や通知を止める",
        Page.DATE to "日付と時刻。時計のずれ、時間帯、24時間表示",
        Page.LANGUAGE to "言語。表示する言葉",
        Page.KEYBOARD to "キーボード。文字入力に使うアプリ",
        Page.ACCESSIBILITY to "ユーザー補助。見えにくい、聞こえにくい、操作しにくい人のための機能",
        Page.ABOUT_PHONE to "端末情報。機種名、型番、電話番号、Androidのバージョン",
        Page.SECURITY to "セキュリティ。画面ロック、暗証番号、指紋、顔認証",
        Page.ACCOUNTS to "アカウント。Googleなどのアカウントの一覧、同期",
        Page.PRINTING to "印刷。プリンター",
    )

    /**
     * Pages people ask for that have no public Android action: the model may name them, code opens nothing for them
     * (without them it picked the nearest page it had).
     */
    private val NO_ACTION = listOf(
        "SOFTWARE_UPDATE" to "ソフトウェア更新。本体を最新にする",
        "BACKUP" to "バックアップ。中身の控え、機種変更、初期化",
        "WALLPAPER" to "壁紙。ホーム画面の写真",
        "SCREEN_TIME" to "利用時間。使いすぎ防止、子どもの制限",
    )

    val KEYS: List<String> = Page.entries.map { it.name } + NO_ACTION.map { it.first } + NONE

    val SYSTEM: String = "You choose which Android Settings page a user wants to see. Choose by meaning: the user often describes a " +
        "problem or what they want to find out, not the page's name. Reply NONE when no listed page fits, when the user " +
        "asks to change something directly instead of seeing a page, when it is about another app, or when it is not a " +
        "request for a settings page.\nPages:\n" +
        (SEES.map { (k, d) -> "${k.name}: $d" } + NO_ACTION.map { (k, d) -> "$k: $d" }).joinToString("\n") +
        "\nReply with one JSON object: {\"page\":\"<KEY>\"}"

    const val THEN = "then"
    const val TELL = "TELL"
    val THENS: List<String> = listOf("SHOW", TELL)

    /** [SYSTEM] with the second question of [PageChooser.choosePageFor]. */
    val SYSTEM_THEN: String = SYSTEM.substringBeforeLast("\nReply with one JSON object") +
        "\nAlso choose \"then\": TELL when the user wants to be told a fact (a number, a name, a version, a state, yes or no) that has " +
        "to be read in the settings; SHOW when the user wants to see the page or go there." +
        "\nReply with one JSON object: {\"page\":\"<KEY>\",\"then\":\"SHOW|TELL\"}"

    fun body(model: String, command: String): JsonObject = buildJsonObject {
        put("model", model)
        putJsonArray("messages") {
            add(buildJsonObject { put("role", "system"); put("content", SYSTEM) })
            add(buildJsonObject { put("role", "user"); put("content", command) })
        }
        put("temperature", 0)
        put("max_tokens", 24)
        put("stream", false)
        putJsonObject("chat_template_kwargs") { put("enable_thinking", false) }
        putJsonObject("response_format") {
            put("type", "json_schema")
            putJsonObject("json_schema") {
                put("name", "page")
                put("strict", true)
                putJsonObject("schema") {
                    put("type", "object")
                    putJsonObject("properties") {
                        putJsonObject("page") { put("type", "string"); putJsonArray("enum") { KEYS.forEach { add(it) } } }
                    }
                    putJsonArray("required") { add("page") }
                    put("additionalProperties", false)
                }
            }
        }
    }

    /** The page named by [raw], or null for NONE, a page without an action, or anything that is not exactly one key. */
    fun parse(raw: String): Page? {
        val key = (ActionParser.extractObject(raw)?.get("page") as? JsonPrimitive)?.contentOrNull ?: return null
        return Page.entries.firstOrNull { it.name == key }
    }

    /** [parse] with the second answer; anything but exactly [TELL] means the page is enough. */
    fun parseFor(raw: String): PageChoice? = parse(raw)?.let { page ->
        PageChoice(page, (ActionParser.extractObject(raw)?.get(THEN) as? JsonPrimitive)?.contentOrNull == TELL)
    }
}
