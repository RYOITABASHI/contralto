package dev.contralto.core.mode

import dev.contralto.core.mode.DeviceStatus.Net
import dev.contralto.core.mode.DeviceStatus.Query
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DeviceStatusTest {
    /** AndroidWorld, 12-28: "What is the location of my Family reunion event" was answered with "Location is on". */
    @Test fun aPlaceIsNotTheLocationSwitch() {
        fun en(t: String) = DeviceStatus.parse(t, dev.contralto.core.i18n.Lang.EN)
        fun zh(t: String) = DeviceStatus.parse(t, dev.contralto.core.i18n.Lang.ZH)
        for (t in listOf("What is the location of my Family reunion event in Simple Calendar Pro? Answer with the location only.", "What's the location of the meeting?", "what is my location",
            "Is the location on the invitation right?", "Which location is it?", "What is the location status of my parcel?", "Tell me the location for tomorrow's dinner")) assertNull(en(t), t)
        for (t in listOf("Is location on?", "is my location on", "Is the location turned off right now?", "is location on or off", "Are location services enabled?", "What's the location status?",
            "tell me if location is on", "Is location on on my phone?", "is GPS on")) assertEquals(Query.LOCATION, en(t), t)
        for (t in listOf("写真の位置情報は？", "予定の場所は？", "イベントの位置情報は何？")) assertNull(DeviceStatus.parse(t), t)
        for (t in listOf("位置情報は？", "スマホの位置情報はオン？", "GPSはついてる？")) assertEquals(Query.LOCATION, DeviceStatus.parse(t), t)
        for (t in listOf("照片的位置信息是什么？", "会议的定位呢")) assertNull(zh(t), t)
        for (t in listOf("定位开着吗", "手机的定位开着吗")) assertEquals(Query.LOCATION, zh(t), t)
    }

    @Test fun questionsNotRequests() {
        assertEquals(Query.WIFI, DeviceStatus.parse("Wi-Fiの状態は？"))
        assertEquals(Query.WIFI, DeviceStatus.parse("WiFiつながってる？"))
        assertEquals(Query.WIFI, DeviceStatus.parse("Wi-Fiはオン？"))
        assertEquals(Query.BLUETOOTH, DeviceStatus.parse("Bluetoothの状態は？"))
        assertEquals(Query.BATTERY, DeviceStatus.parse("バッテリーは？"))
        assertEquals(Query.BATTERY, DeviceStatus.parse("電池残量どれくらい"))
        assertEquals(Query.BATTERY, DeviceStatus.parse("充電してる？"))
        assertEquals(Query.TIME, DeviceStatus.parse("今何時？"))
        assertEquals(Query.DATE, DeviceStatus.parse("今日は何曜日？"))
        assertEquals(Query.DATE, DeviceStatus.parse("今日何日？"))
        assertEquals(Query.VOLUME, DeviceStatus.parse("音量はいくつ？"))
        assertEquals(Query.RINGER, DeviceStatus.parse("マナーモードになってる？"))
        assertEquals(Query.AIRPLANE, DeviceStatus.parse("機内モードはオン？"))
        assertEquals(Query.MOBILE_DATA, DeviceStatus.parse("モバイルデータはオン？"))
        assertEquals(Query.LOCATION, DeviceStatus.parse("位置情報はオンになってる？"))
        assertEquals(Query.DND, DeviceStatus.parse("おやすみモードになってる？"))
        // Owner-style variants (2026-12-18).
        mapOf(
            "充電の状態は？" to Query.BATTERY, "充電どう？" to Query.BATTERY, "充電してる？" to Query.BATTERY,
            "バッテリーは？" to Query.BATTERY, "電池あとどれくらい？" to Query.BATTERY, "残量は？" to Query.BATTERY,
            "Wi-Fiつながってる？" to Query.WIFI, "ネットつながってる？" to Query.INTERNET, "インターネットは？" to Query.INTERNET,
            "何時？" to Query.TIME, "今日何日？" to Query.DATE, "何曜日？" to Query.DATE, "音量いくつ？" to Query.VOLUME,
        ).forEach { (q, want) -> assertEquals(want, DeviceStatus.parse(q), q) }
        // Changes / opening settings are never status questions.
        assertNull(DeviceStatus.parse("Wi-Fiをオンにして"))
        assertNull(DeviceStatus.parse("設定でWi-Fiを開いて"))
        assertNull(DeviceStatus.parse("Wi-Fiの設定を開いて"))
        assertNull(DeviceStatus.parse("音量を上げて"))
        assertNull(DeviceStatus.parse("マナーモードにして"))
        assertNull(DeviceStatus.parse("機内モードをオフにして"))
        assertNull(DeviceStatus.parse("7時に起こして"))
        assertNull(DeviceStatus.parse("到着は何時？"))       // navigation ETA
        assertNull(DeviceStatus.parse("何時に着く？"))
        assertNull(DeviceStatus.parse("何時に到着する？"))
        assertNull(DeviceStatus.parse("何時ごろ着く"))
        assertNull(DeviceStatus.parse("何時に着きそう？"))
        // Bare change requests (no にして).
        assertNull(DeviceStatus.parse("機内モードをオフ"))
        assertNull(DeviceStatus.parse("Wi-Fiオフ"))
        assertNull(DeviceStatus.parse("音量上げ"))
        assertNull(DeviceStatus.parse("Bluetooth切って"))
        assertEquals(Query.WIFI, DeviceStatus.parse("Wi-Fiはオンですか"))
        assertEquals(Query.AIRPLANE, DeviceStatus.parse("機内モードはオフ？"))
        // Without ？ (the recogniser drops it): topic particle / question endings = question, bare = change.
        assertEquals(Query.WIFI, DeviceStatus.parse("Wi-Fiはオン"))
        assertEquals(Query.AIRPLANE, DeviceStatus.parse("機内モードってオフ"))
        assertEquals(Query.WIFI, DeviceStatus.parse("Wi-Fiオンなの"))
        assertEquals(Query.BLUETOOTH, DeviceStatus.parse("Bluetoothオンかな"))
        assertEquals(Query.BATTERY, DeviceStatus.parse("充電してる"))
        assertEquals(Query.RINGER, DeviceStatus.parse("マナーモードになってる"))
        assertEquals(Query.WIFI, DeviceStatus.parse("Wi-Fiの状態は"))
        assertNull(DeviceStatus.parse("Wi-Fiオン"))
        assertNull(DeviceStatus.parse("Wi-Fiをオン"))
        assertNull(DeviceStatus.parse("機内モードオフ"))
        assertNull(DeviceStatus.parse("明日の天気は？"))
        assertNull(DeviceStatus.parse("今日は雨？"))
    }

    @Test fun wifiBehindAVpnIsStillConnected() {
        // 2026-12-18: default network = Wi-Fi, plus Tailscale VPN and LTE.
        val nets = listOf(Net(setOf("CELLULAR")), Net(setOf("VPN")), Net(setOf("WIFI")))
        assertTrue(DeviceStatus.wifiConnected(nets))
        assertFalse(DeviceStatus.wifiConnected(listOf(Net(setOf("CELLULAR")), Net(setOf("VPN")))))
        assertEquals("Wi-Fiはオンで、接続されています", DeviceStatus.wifiAnswer(enabled = true, connected = true))
        assertEquals("Wi-Fiはオンですが、どこにも接続されていません", DeviceStatus.wifiAnswer(true, false))
        assertEquals("Wi-Fiはオフです", DeviceStatus.wifiAnswer(false, false))
    }

    @Test fun answers() {
        assertEquals("電池は80%、充電中です", DeviceStatus.batteryAnswer(80, charging = true))
        assertEquals("電池は57%です", DeviceStatus.batteryAnswer(57, charging = false))
        assertEquals("Wi-Fiでつながっています", DeviceStatus.internetAnswer(listOf(Net(setOf("VPN")), Net(setOf("WIFI")))))
        assertEquals("モバイルデータでつながっています", DeviceStatus.internetAnswer(listOf(Net(setOf("CELLULAR")))))
        assertEquals("インターネットにつながっていません", DeviceStatus.internetAnswer(listOf(Net(setOf("VPN")))))
        assertEquals("12時5分です", DeviceStatus.timeAnswer(12, 5))
        assertEquals("12月18日、金曜日です", DeviceStatus.dateAnswer(12, 18, 5))
        assertEquals("メディアの音量は60%です", DeviceStatus.volumeAnswer(9, 15, muted = false))
        assertEquals("メディアの音量は0、消音です", DeviceStatus.volumeAnswer(0, 15, false))
        assertEquals("マナーモード（バイブ）です", DeviceStatus.ringerAnswer(1))
        assertEquals("機内モードはオフです", DeviceStatus.onOffAnswer(Query.AIRPLANE, false))
        assertEquals("おやすみモードはオンです", DeviceStatus.onOffAnswer(Query.DND, true))
    }
}
