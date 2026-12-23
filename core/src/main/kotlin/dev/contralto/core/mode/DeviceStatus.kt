package dev.contralto.core.mode

import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.ModeMessages
import dev.contralto.core.rules.phrases.StatusPhrases

/**
 * Device-status questions (「Wi-Fiの状態は？」「バッテリーは？」「今何時？」…) answered from the system at tier 0, never
 * guessed from a screenshot — the brain read the Home screen and said Wi-Fi was not connected while it was
 * (2026-12-18). Questions only: anything that asks for a change goes on to the usual tiers. [lang]: the command's
 * language (its phrase table [StatusPhrases], the answer's [ModeMessages]); Japanese by default.
 */
object DeviceStatus {
    enum class Query { INTERNET, WIFI, BLUETOOTH, AIRPLANE, MOBILE_DATA, LOCATION, DND, RINGER, VOLUME, BATTERY, DATE, TIME }

    fun parse(command: String, lang: Lang = Lang.JA): Query? {
        val t = StatusPhrases.of(lang)
        val c = t.clean(command)
        if (t.change.containsMatchIn(c) || !t.question.containsMatchIn(c)) return null
        val key = t.keys.firstOrNull { (_, r) -> r.containsMatchIn(c) }?.first ?: return null
        if (key == "TIME" && t.arrival.containsMatchIn(c)) return null
        return Query.valueOf(key)
    }

    /** One network as ConnectivityManager reports it: its transports ("WIFI", "CELLULAR", "VPN", …). */
    data class Net(val transports: Set<String>)

    /**
     * Wi-Fi is connected when any network has the Wi-Fi transport. The default network may be a VPN (Tailscale) on
     * top of Wi-Fi, so the default network's type alone is not the answer.
     */
    fun wifiConnected(networks: List<Net>): Boolean = networks.any { "WIFI" in it.transports }

    fun wifiAnswer(enabled: Boolean, connected: Boolean, lang: Lang = Lang.JA): String {
        val m = ModeMessages.of(lang)
        return when {
            connected -> m.wifiConnected
            enabled -> m.wifiOnNotConnected
            else -> m.wifiOff
        }
    }

    /**
     * 「ネットつながってる？」: through Wi-Fi when a validated network has the Wi-Fi transport, else mobile data; a VPN
     * alone (Tailscale) is not a connection.
     */
    fun internetAnswer(validated: List<Net>, lang: Lang = Lang.JA): String {
        val m = ModeMessages.of(lang)
        return when {
            validated.any { "WIFI" in it.transports } -> m.internetWifi
            validated.any { "CELLULAR" in it.transports } -> m.internetMobile
            else -> m.internetNone
        }
    }

    fun bluetoothAnswer(enabled: Boolean, lang: Lang = Lang.JA): String =
        ModeMessages.of(lang).let { if (enabled) it.bluetoothOn else it.bluetoothOff }

    fun batteryAnswer(level: Int, charging: Boolean, lang: Lang = Lang.JA) = ModeMessages.of(lang).battery(level.coerceIn(0, 100), charging)
    fun timeAnswer(hour: Int, minute: Int, lang: Lang = Lang.JA) = ModeMessages.of(lang).time(hour, minute)
    /** [weekday]: ISO, Monday = 1 … Sunday = 7. */
    fun dateAnswer(month: Int, day: Int, weekday: Int, lang: Lang = Lang.JA) = ModeMessages.of(lang).date(month, day, weekday)

    /** Media volume as a percentage of the stream's range (rounded); 0 or muted → 「消音」. */
    fun volumeAnswer(level: Int, max: Int, muted: Boolean, lang: Lang = Lang.JA): String {
        val m = ModeMessages.of(lang)
        if (muted || level <= 0 || max <= 0) return m.volumeMuted
        return m.volume(Math.round(level * 100f / max))
    }

    /** AudioManager ringer mode: 0 silent, 1 vibrate, 2 normal. */
    fun ringerAnswer(mode: Int, lang: Lang = Lang.JA): String {
        val m = ModeMessages.of(lang)
        return when (mode) {
            0 -> m.ringerSilent
            1 -> m.ringerVibrate
            else -> m.ringerNormal
        }
    }

    fun onOffAnswer(q: Query, on: Boolean, lang: Lang = Lang.JA): String {
        val m = ModeMessages.of(lang)
        return m.onOff(when (q) {
            Query.AIRPLANE -> m.airplaneMode
            Query.MOBILE_DATA -> m.mobileData
            Query.LOCATION -> m.location
            Query.DND -> m.doNotDisturb
            else -> q.name
        }, on)
    }
}
