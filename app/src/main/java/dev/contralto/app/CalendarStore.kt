package dev.contralto.app

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Instances
import dev.contralto.core.ask.CalendarEntries
import dev.contralto.core.ask.CalendarEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.LocalDate
import java.time.ZoneOffset

/**
 * Reads Android's calendar store (READ_CALENDAR only: the app has no permission to write, so nothing can be added,
 * changed or deleted). Android grants all calendars at once; only those of the chosen account are read here.
 * Nothing that is read is logged or kept.
 */
class CalendarStore(context: Context) {
    private val context = context.applicationContext

    fun allowed(): Boolean = context.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED

    private class Cal(val id: Long, val account: String, val synced: Boolean)

    /** The calendars that are shown in the calendar app, without those of public holidays; null = not readable. */
    private fun calendars(): List<Cal>? = runCatching {
        val columns = arrayOf(Calendars._ID, Calendars.ACCOUNT_NAME, Calendars.SYNC_EVENTS, Calendars.OWNER_ACCOUNT, Calendars.ACCOUNT_TYPE)
        context.contentResolver.query(Calendars.CONTENT_URI, columns, "${Calendars.VISIBLE} = 1", null, null)?.use { c ->
            buildList {
                while (c.moveToNext()) {
                    if (c.getString(3).orEmpty().contains(HOLIDAYS)) continue
                    // A calendar that lives only on this phone has nothing to be synchronised with.
                    add(Cal(c.getLong(0), c.getString(1).orEmpty(), c.getInt(2) == 1 || c.getString(4) == CalendarContract.ACCOUNT_TYPE_LOCAL))
                }
            }
        }
    }.getOrNull()

    fun accounts(): List<String> = if (allowed()) calendars().orEmpty().map { it.account }.filter { it.isNotBlank() }.distinct().sorted() else emptyList()

    /** [account] null: all accounts. Null is returned when the store or the chosen account is not there. */
    suspend fun read(account: String?, from: LocalDate, until: LocalDate): CalendarEntries? = withContext(Dispatchers.IO) {
        if (!allowed()) return@withContext null
        val cals = calendars()?.filter { account == null || it.account == account }?.takeIf { it.isNotEmpty() } ?: return@withContext null
        // A day more on both sides: all-day entries are stored in UTC.
        val uri = Instances.CONTENT_URI.buildUpon().also {
            ContentUris.appendId(it, from.minusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
            ContentUris.appendId(it, until.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli())
        }.build()
        val columns = arrayOf(Instances.TITLE, Instances.BEGIN, Instances.END, Instances.ALL_DAY, Instances.EVENT_LOCATION, Instances.STATUS, Instances.SELF_ATTENDEE_STATUS)
        val mine = "${Instances.CALENDAR_ID} IN (${cals.joinToString(",") { it.id.toString() }})"
        runCatching {
            context.contentResolver.query(uri, columns, mine, null, "${Instances.BEGIN} ASC")?.use { c ->
                val out = ArrayList<CalendarEntry>()
                while (c.moveToNext()) {
                    if (!c.isNull(5) && c.getInt(5) == Instances.STATUS_CANCELED) continue
                    if (!c.isNull(6) && c.getInt(6) == CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED) continue
                    out += CalendarEntry(c.getString(0).orEmpty(), c.getLong(1), c.getLong(2), c.getInt(3) == 1, c.getString(4).orEmpty())
                }
                CalendarEntries(out, cals.all { it.synced })
            }
        }.getOrNull()
    }

    private companion object { const val HOLIDAYS = "#holiday@group" }
}
