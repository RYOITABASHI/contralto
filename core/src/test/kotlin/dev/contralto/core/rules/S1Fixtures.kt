package dev.contralto.core.rules

import dev.contralto.core.AppEntry
import dev.contralto.core.Bounds
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.UiNode
import kotlinx.serialization.json.Json

/** Test fixtures shared by the S1 tests (rules / safety / cache). */
object S1Fixtures {
    private val json = Json { ignoreUnknownKeys = true }

    /** Real (scrubbed) uiautomator dumps from the Galaxy Z Fold6, converted to ScreenSnapshot. */
    fun load(name: String): ScreenSnapshot {
        val text = S1Fixtures::class.java.getResource("/s1/$name")!!.readText(Charsets.UTF_8)
        return json.decodeFromString(ScreenSnapshot.serializer(), text)
    }

    val settings: ScreenSnapshot by lazy { load("settings_connections.json") }
    val calculator: ScreenSnapshot by lazy { load("calculator.json") }

    val apps = listOf(
        AppEntry("設定", "com.android.settings"),
        AppEntry("カメラ", "com.sec.android.app.camera"),
        AppEntry("時計", "com.sec.android.app.clockpackage"),
        AppEntry("電卓", "com.sec.android.app.popupcalculator"),
        AppEntry("Chrome", "com.android.chrome"),
        AppEntry("YouTube", "com.google.android.youtube"),
        AppEntry("YT Music", "com.google.android.apps.youtube.music"),
        AppEntry("ギャラリー", "com.sec.android.gallery3d"),
        AppEntry("フォト", "com.google.android.apps.photos"),
        AppEntry("カレンダー", "com.samsung.android.calendar"),
        AppEntry("Google カレンダー", "com.google.android.calendar"),
        AppEntry("LINE", "jp.naver.line.android"),
        AppEntry("PayPay", "jp.ne.paypay.android.app"),
        AppEntry("メモ帳", "com.example.memo", aliases = listOf("メモ")),
        AppEntry("メモリークリーナー", "com.example.cleaner"),
    )

    /** Builds a tiny screen from node specs. */
    class Builder(val pkg: String = "com.example.app", val w: Int = 1080, val h: Int = 2400) {
        val nodes = ArrayList<UiNode>()
        init {
            nodes += UiNode(0, -1, className = "android.widget.FrameLayout", bounds = Bounds(0, 0, w, h))
        }
        fun add(
            parent: Int = 0,
            text: String? = null,
            desc: String? = null,
            hint: String? = null,
            rid: String? = null,
            cls: String = "android.widget.TextView",
            b: Bounds = Bounds(0, 100 * nodes.size, 500, 100 * nodes.size + 80),
            clickable: Boolean = false,
            editable: Boolean = false,
            enabled: Boolean = true,
            visible: Boolean = true,
            scrollable: Boolean = false,
        ): Int {
            val id = nodes.size
            nodes += UiNode(
                id, parent, text = text, contentDescription = desc, hintText = hint, resourceId = rid,
                className = cls, bounds = b, clickable = clickable, editable = editable, enabled = enabled,
                visibleToUser = visible, scrollable = scrollable,
            )
            return id
        }
        fun build(secure: Boolean = false, activity: String? = "$pkg.Main") =
            ScreenSnapshot(pkg, activity, w, h, nodes.toList(), secure = secure)
    }

    /** A synthetic ~500-node feed-like screen; the only "設定" button is near the end. */
    fun bigScreen(n: Int = 500): ScreenSnapshot {
        val b = Builder("com.example.feed")
        val list = b.add(cls = "androidx.recyclerview.widget.RecyclerView", rid = "com.example.feed:id/list")
        var i = 0
        while (b.nodes.size < n - 3) {
            val y = 200 + (i % 20) * 110
            val row = b.add(list, cls = "android.widget.LinearLayout", rid = "com.example.feed:id/row", clickable = true,
                b = Bounds(0, y, 1080, y + 100))
            b.add(row, text = "投稿タイトル $i ラーメン 醤油 とんこつ", rid = "com.example.feed:id/title", b = Bounds(20, y, 800, y + 50))
            b.add(row, text = "説明文 $i ここに長いテキストが入ります", rid = "com.example.feed:id/body", b = Bounds(20, y + 50, 800, y + 100))
            b.add(row, desc = "いいね $i", rid = "com.example.feed:id/like", cls = "android.widget.ImageButton", clickable = true,
                b = Bounds(900, y, 1000, y + 100))
            i++
        }
        b.add(cls = "android.widget.ImageButton", desc = "設定", rid = "com.example.feed:id/settings", clickable = true,
            b = Bounds(980, 40, 1060, 120))
        return b.build()
    }
}
