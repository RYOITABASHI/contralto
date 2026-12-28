package dev.contralto.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import android.service.notification.NotificationListenerService
import dev.contralto.core.ask.Notice
import dev.contralto.core.collect.CollectPolicy

/**
 * Lets Contralto look at the notifications when the owner asks for them ([NoticeSettings], off by default). It does nothing when
 * one arrives and keeps none: [current] reads what is there at that moment.
 */
class NoticeListener : NotificationListenerService() {
    override fun onListenerConnected() { connected = this }
    override fun onListenerDisconnected() { if (connected === this) connected = null }
    override fun onDestroy() { if (connected === this) connected = null; super.onDestroy() }

    companion object {
        @Volatile private var connected: NoticeListener? = null

        /** Android takes a while to notice that the service was switched off; this ends the connection at once. */
        fun disconnect() { connected?.let { runCatching { it.requestUnbind() } }; connected = null }

        /** Null: Android has not connected the service (yet). */
        fun current(c: Context, protectedApps: Set<String>): List<Notice>? {
            val all = runCatching { connected?.activeNotifications }.getOrNull() ?: return null
            val pm = c.packageManager
            return all.mapNotNull { sbn ->
                val n = sbn.notification ?: return@mapNotNull null
                if (sbn.packageName == c.packageName || sbn.isOngoing || n.flags and Notification.FLAG_GROUP_SUMMARY != 0 ||
                    n.category in listOf(Notification.CATEGORY_TRANSPORT, Notification.CATEGORY_PROGRESS, Notification.CATEGORY_SERVICE)) return@mapNotNull null
                val x = n.extras
                fun s(k: String) = x.getCharSequence(k)?.toString()?.trim().orEmpty()
                val title = s(Notification.EXTRA_TITLE).ifEmpty { s(Notification.EXTRA_CONVERSATION_TITLE) }
                val text = s(Notification.EXTRA_TEXT).ifEmpty { s(Notification.EXTRA_BIG_TEXT) }
                if (title.isEmpty() && text.isEmpty()) return@mapNotNull null
                val label = runCatching { pm.getApplicationLabel(pm.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrNull()
                Notice(sbn.packageName, label ?: x.getString("android.substName") ?: c.getString(R.string.notice_other_app), title, text, sbn.postTime,
                    closed = CollectPolicy.isMoneyOrAuth(sbn.packageName, label) || sbn.packageName in protectedApps || n.visibility == Notification.VISIBILITY_SECRET)
            }
        }
    }
}

/** On = the service exists for Android and the owner has given it access. Off, Android does not even list it, so nothing reaches the app. */
object NoticeSettings {
    private fun component(c: Context) = ComponentName(c, NoticeListener::class.java)

    fun wanted(c: Context): Boolean =
        c.packageManager.getComponentEnabledSetting(component(c)) == PackageManager.COMPONENT_ENABLED_STATE_ENABLED

    fun allowed(c: Context): Boolean = c.getSystemService(NotificationManager::class.java).isNotificationListenerAccessGranted(component(c))

    fun on(c: Context): Boolean = wanted(c) && allowed(c)

    fun want(c: Context, on: Boolean) {
        if (!on) NoticeListener.disconnect()
        c.packageManager.setComponentEnabledSetting(component(c),
            if (on) PackageManager.COMPONENT_ENABLED_STATE_ENABLED else PackageManager.COMPONENT_ENABLED_STATE_DISABLED, PackageManager.DONT_KILL_APP)
        // Access given earlier: connect again after [NoticeListener.disconnect].
        if (on && allowed(c)) runCatching { NotificationListenerService.requestRebind(component(c)) }
    }

    /** The system page with the access switch: Contralto's own where Android has one, else the list. */
    fun openAccess(a: Activity) {
        val own = if (Build.VERSION.SDK_INT >= 30) Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS)
            .putExtra(Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME, component(a).flattenToString()) else null
        for (i in listOfNotNull(own, Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS), Intent(Settings.ACTION_SETTINGS))) {
            try { a.startActivity(i); return } catch (_: ActivityNotFoundException) {} catch (_: SecurityException) {}
        }
    }
}
