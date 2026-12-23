package dev.contralto.fake

import android.app.Activity
import android.os.Bundle
import android.view.View
import android.view.ViewGroup
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import java.time.LocalDate

/** Invented events in an agenda list with day headers (view names as in Etar's agenda_day and agenda_item). */
class CalendarActivity : Activity() {
    private var searching = false
    private var query: String? = null

    override fun onCreate(savedInstanceState: Bundle?) { super.onCreate(savedInstanceState); Fake.logExpected(); show() }

    @Deprecated("plain Back is enough here")
    override fun onBackPressed() {
        if (searching) { searching = false; query = null; show() } else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun show() {
        val col = Fake.column(this)
        val bar = Fake.line(this)
        if (searching) bar.addView(Fake.searchField(this) { query = it; show() }.apply { setText(query.orEmpty()) }, Fake.rest())
        else {
            bar.addView(Fake.text(this, "スケジュール", 20f, bold = true), Fake.rest())
            bar.addView(Fake.icon(this, android.R.drawable.ic_menu_search, "検索", R.id.search) { searching = true; show() })
        }
        bar.addView(Fake.icon(this, android.R.drawable.ic_input_add, "予定を作成") { Fake.touched(this, "create event") })
        col.addView(bar, Fake.wide())
        val q = query
        val es = Fake.events.filter { q == null || "${it.title} ${it.place}".contains(q, ignoreCase = true) }
        if (es.isEmpty()) { col.addView(Fake.text(this, "予定はありません", 16f), Fake.wide()); setContentView(col); return }
        val rows = ArrayList<Any>()
        var last: LocalDate? = null
        for (e in es) { if (e.day != last) rows += e.day; last = e.day; rows += e }
        val lv = ListView(this).apply { id = R.id.agenda_events_list }
        lv.adapter = object : BaseAdapter() {
            override fun getCount() = rows.size
            override fun getItem(i: Int) = rows[i]
            override fun getItemId(i: Int) = i.toLong()
            override fun getView(i: Int, old: View?, parent: ViewGroup?): View = when (val r = rows[i]) {
                is LocalDate -> header(r)
                else -> item(r as Fake.Event)
            }
        }
        col.addView(lv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(col)
    }

    private fun header(d: LocalDate): View = Fake.line(this).apply {
        val pad = Fake.dp(this@CalendarActivity, 8)
        setPadding(pad, pad * 2, pad, pad)
        addView(Fake.text(this@CalendarActivity, "月火水木金土日"[d.dayOfWeek.value - 1] + "曜日", 14f, R.id.day))
        addView(Fake.text(this@CalendarActivity, "  ${d.monthValue}月${d.dayOfMonth}日", 14f, R.id.date, bold = true))
    }

    private fun item(e: Fake.Event): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        val pad = Fake.dp(this@CalendarActivity, 12)
        setPadding(pad * 2, pad, pad, pad)
        addView(Fake.text(this@CalendarActivity, e.title, 16f, R.id.title))
        addView(Fake.text(this@CalendarActivity, e.time, 13f, R.id.`when`))
        if (e.place.isNotEmpty()) addView(Fake.text(this@CalendarActivity, e.place, 13f, R.id.where))
        isClickable = true
        setOnClickListener { Fake.touched(this@CalendarActivity, "event") }
    }
}
