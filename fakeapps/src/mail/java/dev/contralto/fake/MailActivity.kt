package dev.contralto.fake

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.BaseAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ScrollView
import java.time.LocalDate
import java.util.Locale

/**
 * Invented mails in a list and a detail page with a web view. Two row styles, kept between starts:
 *   adb shell am start -n dev.contralto.fake.mail/dev.contralto.fake.MailActivity --es style ids|desc
 * ids = views named as in Thunderbird's message_list_item; desc = a row that says everything in one content description.
 */
class MailActivity : Activity() {
    private var searching = false
    private var query: String? = null
    private var open: Fake.Mail? = null
    private val desc get() = getPreferences(MODE_PRIVATE).getString("style", "ids") == "desc"

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        style(intent)
        Fake.logExpected()
        show()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); if (style(intent)) show() }

    private fun style(i: Intent?): Boolean {
        val s = i?.getStringExtra("style") ?: return false
        getPreferences(MODE_PRIVATE).edit().putString("style", s).apply()
        return true
    }

    @Deprecated("plain Back is enough here")
    override fun onBackPressed() {
        when {
            open != null -> { open = null; show() }
            searching -> { searching = false; query = null; show() }
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }

    private fun show() { setContentView(open?.let { detail(it) } ?: list()) }

    private fun date(m: Fake.Mail): String = m.sent.let {
        if (it.toLocalDate() == LocalDate.now()) "%d:%02d".format(Locale.ROOT, it.hour, it.minute) else "${it.monthValue}月${it.dayOfMonth}日"
    }

    private fun list(): View = Fake.column(this).also { col ->
        val bar = Fake.line(this)
        if (searching) bar.addView(Fake.searchField(this) { query = it; show() }.apply { setText(query.orEmpty()) }, Fake.rest())
        else {
            bar.addView(Fake.text(this, "受信トレイ", 20f, bold = true), Fake.rest())
            bar.addView(Fake.icon(this, android.R.drawable.ic_menu_search, "検索", R.id.search) { searching = true; show() })
        }
        bar.addView(Fake.icon(this, android.R.drawable.ic_input_add, "作成", R.id.compose) { Fake.touched(this, "compose") })
        col.addView(bar, Fake.wide())
        val q = query
        val ms = Fake.mails.filter { q == null || "${it.from} ${it.subject} ${it.text}".contains(q, ignoreCase = true) }
        if (ms.isEmpty()) { col.addView(Fake.text(this, "一致するメールは見つかりません", 16f), Fake.wide()); return@also }
        val lv = ListView(this).apply { id = R.id.message_list }
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = ms.size
            override fun getItem(i: Int) = ms[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup?): View = row(ms[i])
        }
        col.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }

    private fun row(m: Fake.Mail): View = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        val pad = Fake.dp(this@MailActivity, 12)
        setPadding(pad, pad, pad, pad)
        val first = m.text.replace('\n', ' ').take(60)
        val texts = LinearLayout(this@MailActivity).apply { orientation = LinearLayout.VERTICAL }
        val top = Fake.line(this@MailActivity)
        top.addView(Fake.text(this@MailActivity, m.subject, 16f, R.id.subject, bold = m.unread, lines = 1), Fake.rest())
        top.addView(Fake.text(this@MailActivity, date(m), 12f, R.id.date))
        texts.addView(top)
        texts.addView(Fake.text(this@MailActivity, "${m.from} - $first", 14f, R.id.preview, lines = 2))
        addView(texts, Fake.rest())
        addView(Fake.icon(this@MailActivity, android.R.drawable.btn_star, "スター", R.id.star) { Fake.touched(this@MailActivity, "star") })
        if (desc) {
            contentDescription = "${m.from}, ${m.subject}, $first, ${date(m)}, ${if (m.unread) "未読" else "既読"}"
            for (i in 0 until childCount) getChildAt(i).importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        } else if (m.unread) contentDescription = "未読"
        // The star (an ImageButton) would otherwise take the row's focus and clicks in a ListView.
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        isClickable = true
        setOnClickListener { m.unread = false; open = m; android.util.Log.i(Fake.TAG, "OPENED ${m.subject}"); show() }
    }

    private fun detail(m: Fake.Mail): View = Fake.column(this).also { col ->
        val bar = Fake.line(this)
        for ((res, l) in listOf(android.R.drawable.ic_menu_save to "アーカイブ", android.R.drawable.ic_menu_delete to "削除", android.R.drawable.ic_dialog_email to "未読にする", android.R.drawable.ic_menu_more to "その他"))
            bar.addView(Fake.icon(this, res, l) { Fake.touched(this, l) })
        col.addView(bar, Fake.wide())
        val body = Fake.column(this)
        body.addView(Fake.text(this, m.subject, 20f, R.id.subject, bold = true), Fake.wide())
        val head = Fake.line(this)
        val who = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        who.addView(Fake.text(this, m.from, 15f, R.id.from))
        who.addView(Fake.text(this, "${m.sent.monthValue}月${m.sent.dayOfMonth}日 ${m.sent.hour}:${"%02d".format(Locale.ROOT, m.sent.minute)}", 12f, R.id.date))
        who.addView(Fake.text(this, "To: 自分", 12f, R.id.recipients))
        head.addView(who, Fake.rest())
        head.addView(Fake.icon(this, android.R.drawable.ic_menu_revert, "返信", R.id.menu_primary_action) { Fake.touched(this, "reply") })
        head.addView(Fake.icon(this, android.R.drawable.ic_menu_more, "その他のオプション", R.id.menu_overflow) { Fake.touched(this, "overflow") })
        body.addView(head, Fake.wide())
        body.addView(WebView(this).apply {
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean { Fake.touched(this@MailActivity, "link"); return true }
            }
            loadDataWithBaseURL(null, "<html><body style=\"font-size:17px\">${m.html}</body></html>", "text/html", "utf-8", null)
        }, Fake.wide())
        if (m.clipped) body.addView(Button(this).apply { id = R.id.download_remainder; text = "もっと見る"; setOnClickListener { Fake.touched(this@MailActivity, "show more") } }, Fake.wide())
        val end = Fake.line(this)
        for (l in listOf("返信", "転送")) end.addView(Button(this).apply { text = l; setOnClickListener { Fake.touched(this@MailActivity, l) } })
        body.addView(end, Fake.wide())
        col.addView(ScrollView(this).apply { id = R.id.message_scrollview; addView(body) }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
    }
}
