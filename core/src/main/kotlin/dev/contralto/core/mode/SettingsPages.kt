package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.ModeMessages
import dev.contralto.core.rules.phrases.SettingsPagesTable

/**
 * 「設定でWi-Fiを開いて」「Bluetoothの設定を開いて」: a settings page opened by its system intent (tier 0; open only,
 * never a toggle). The brain looped Back ↔ click in the Settings pane trying to find Wi-Fi under One UI's 「接続」
 * (2026-12-18).
 */
object SettingsPages {
    /** [fallbacks]: other intent actions for the same page, tried in order when [action] has no activity. */
    enum class Page(val action: String, val label: String, val fallbacks: List<String> = emptyList()) {
        WIFI("android.settings.WIFI_SETTINGS", "Wi-Fi"),
        BLUETOOTH("android.settings.BLUETOOTH_SETTINGS", "Bluetooth"),
        LOCATION("android.settings.LOCATION_SOURCE_SETTINGS", "位置情報"),
        DISPLAY("android.settings.DISPLAY_SETTINGS", "ディスプレイ"),
        SOUND("android.settings.SOUND_SETTINGS", "サウンド"),
        BATTERY("android.intent.action.POWER_USAGE_SUMMARY", "バッテリー", listOf("android.settings.BATTERY_SAVER_SETTINGS")),
        NOTIFICATIONS("android.settings.ALL_APPS_NOTIFICATION_SETTINGS", "通知", listOf("android.settings.NOTIFICATION_SETTINGS")),
        APPS("android.settings.MANAGE_APPLICATIONS_SETTINGS", "アプリ"),
        STORAGE("android.settings.INTERNAL_STORAGE_SETTINGS", "ストレージ"),
        MOBILE_DATA("android.settings.DATA_ROAMING_SETTINGS", "モバイルネットワーク",
            listOf("android.settings.NETWORK_OPERATOR_SETTINGS", "android.settings.WIRELESS_SETTINGS")),
        AIRPLANE("android.settings.AIRPLANE_MODE_SETTINGS", "機内モード"),
        DND("android.settings.ZEN_MODE_SETTINGS", "おやすみモード",
            listOf("android.settings.ZEN_MODE_PRIORITY_SETTINGS", "android.settings.SOUND_SETTINGS")),
        DATE("android.settings.DATE_SETTINGS", "日付と時刻"),
        LANGUAGE("android.settings.LOCALE_SETTINGS", "言語"),
        KEYBOARD("android.settings.INPUT_METHOD_SETTINGS", "キーボード"),
        ACCESSIBILITY("android.settings.ACCESSIBILITY_SETTINGS", "ユーザー補助"),
        ABOUT_PHONE("android.settings.DEVICE_INFO_SETTINGS", "端末情報"),
        TEXT_SIZE("android.settings.TEXT_READING_SETTINGS", "文字サイズ", listOf("android.settings.DISPLAY_SETTINGS")),
        // Public android.provider.Settings actions that only show a page. Never the *_ENROLL, ADD_ACCOUNT, REQUEST_*
        // or VOICE_CONTROL_* ones: those start a change.
        SECURITY("android.settings.SECURITY_SETTINGS", "セキュリティ"),
        ACCOUNTS("android.settings.SYNC_SETTINGS", "アカウント"),
        PRINTING("android.settings.ACTION_PRINT_SETTINGS", "印刷"),
    }

    /** The page [action] really shows: another page when [p] had to fall back to that page's action (said as such). */
    fun shownBy(p: Page, action: String): Page =
        if (action == p.action) p else Page.entries.firstOrNull { it.action == action } ?: p

    /** A command for exactly one page: by its name at tier 0 ([parse]), or Contralto's own [byName]. For choosing a split's pane. */
    fun requested(command: String, lang: Lang = Lang.JA): Page? =
        parse(command, lang) ?: Page.entries.firstOrNull { byName(it, lang) == command }

    /** Contralto's own command for [p], after a model chose it ([requested] takes it for exactly this page). */
    fun byName(p: Page, lang: Lang = Lang.JA): String = ModeMessages.of(lang).settingsName(p).let { name ->
        when (lang) {
            Lang.JA -> "${name}の設定を開いて"
            Lang.EN -> "open $name settings"
            Lang.ZH -> "打开${name}设置"
        }
    }

    /** [lang]: the command's language (its table [SettingsPagesTable]). */
    fun parse(command: String, lang: Lang = Lang.JA): Page? {
        val t = SettingsPagesTable.of(lang)
        val spoken = t.spoken(command) ?: return null
        if (spoken.name.isEmpty()) return null
        val key = t.pages.firstOrNull { (_, r) -> r.matches(spoken.name) }?.first ?: return null
        // Short generic words (画面, 音, アプリ, 通知 …) only with 設定 named: 「画面を見せて」 is not a settings page.
        val generic = key in setOf("DISPLAY", "SOUND", "APPS", "NOTIFICATIONS", "BATTERY", "STORAGE", "LANGUAGE")
        if (generic && !spoken.settingsNamed) return null
        return Page.valueOf(key)
    }

    fun opened(p: Page, lang: Lang = Lang.JA): String = ModeMessages.of(lang).settingsOpened(p)

    /** The first of the page's actions this device can open ([available]: has an activity), or null. */
    fun resolve(p: Page, available: (String) -> Boolean): String? = (listOf(p.action) + p.fallbacks).firstOrNull(available)

    /** What was said, and the outcome: "ok" only when the page really opened where asked. */
    data class Opened(val said: String, val outcome: String = OK) { val ok get() = outcome == OK }
    const val OK = "ok"
    /** No activity on this device for the page or its fallbacks. */
    const val UNAVAILABLE = "unavailable"
    /** Opened, but the split's Settings pane did not take it (the split got hidden / changed). */
    const val PANE_LOST = "pane_lost"
    /** Started, but the app that was in front before is in front again: the page closed by itself. */
    const val CLOSED = "closed"

    /**
     * The split's Settings pane task among [shown] (visible tasks of display 0, `am stack list`): the Settings task
     * whose bounds are the pane's ([paneBounds]), else the only Settings task shown. Null: not a split / not found.
     */
    fun paneTask(shown: List<Layouts.Shown>, paneBounds: dev.contralto.core.Bounds?, pkg: String = SETTINGS): Int? {
        if (shown.size < 2) return null
        val s = shown.filter { it.pkg == pkg }
        return (s.firstOrNull { it.bounds == paneBounds } ?: s.singleOrNull())?.taskId
    }

    /**
     * After opening a page into the split's Settings pane ([paneTask] before): the split is as it was — the same
     * places taken, every other pane's task still in its place — and a Settings task (any id) fills the pane's place.
     * Android reused an older fullscreen Settings task and hid the split (2026-12-18, plain start); with `--task`,
     * One UI's deep-link trampoline moved the page into the older Settings task, which WMShell put into the pane:
     * correct for the owner, so a different task id there is fine. Device, integrate 1e896d0: Chrome | Maps split,
     * the trampoline put the page into a NEW Settings task in the right stage while the replaced Maps task was still
     * listed there: places are compared as a set (several tasks of one stage share its bounds).
     */
    fun stayedInPane(before: List<Layouts.Shown>, after: List<Layouts.Shown>, paneTask: Int, pkg: String = SETTINGS): Boolean {
        val pane = before.firstOrNull { it.taskId == paneTask } ?: return false
        val places = { l: List<Layouts.Shown> -> l.map { it.bounds }.toSet() }
        return places(after) == places(before) &&
            before.filter { it.taskId != paneTask }.all { b -> after.any { it.taskId == b.taskId && it.bounds == b.bounds } } &&
            after.any { it.pkg == pkg && it.bounds == pane.bounds }
    }

    const val SETTINGS = "com.android.settings"
}
