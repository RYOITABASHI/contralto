package dev.contralto.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import dev.contralto.core.AppEntry
import java.util.concurrent.Executors

/**
 * Launchable apps (MAIN/LAUNCHER activities) with their labels. Loaded once in the background,
 * cached, and reloaded when packages are added / removed / changed.
 */
class AppCatalog(context: Context, private val choices: AppChoices? = null) {
    private val ctx = context.applicationContext
    private val io = Executors.newSingleThreadExecutor { r -> Thread(r, "contralto-apps").apply { isDaemon = true } }
    @Volatile private var cache: List<AppEntry>? = null
    private var registered = false

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { refreshAsync() }
    }

    fun start() {
        refreshAsync()
        val f = IntentFilter().apply {
            addAction(Intent.ACTION_PACKAGE_ADDED)
            addAction(Intent.ACTION_PACKAGE_REMOVED)
            addAction(Intent.ACTION_PACKAGE_CHANGED)
            addAction(Intent.ACTION_PACKAGE_REPLACED)
            addDataScheme("package")
        }
        ctx.registerReceiver(receiver, f, Context.RECEIVER_NOT_EXPORTED)
        registered = true
    }

    fun stop() {
        if (registered) runCatching { ctx.unregisterReceiver(receiver) }
        registered = false
    }

    /**
     * Cached list; loads synchronously only if the background load has not finished yet. The user's app choices are
     * merged in as their own aliases (the same list object is returned until the apps or the choices change).
     */
    fun apps(): List<AppEntry> {
        val base = cache ?: synchronized(this) { cache ?: load() }
        val c = choices ?: return base
        val v = c.all()
        merged?.let { (b, ver, list) -> if (b === base && ver == v) return list }
        val byPkg = v.entries.groupBy({ it.value }, { it.key })
        val list = if (byPkg.isEmpty()) base else base.map { a -> byPkg[a.packageName]?.let { a.copy(aliases = a.aliases + it) } ?: a }
        merged = Triple(base, v, list)
        return list
    }

    @Volatile private var merged: Triple<List<AppEntry>, Map<String, String>, List<AppEntry>>? = null

    fun refreshAsync() { io.execute { synchronized(this) { load() } } }

    private fun load(): List<AppEntry> {
        val t0 = System.nanoTime()
        val pm = ctx.packageManager
        val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(intent, 0)
            .asSequence()
            .filter { it.activityInfo.packageName != ctx.packageName }
            .map { AppEntry(label = it.loadLabel(pm).toString(), packageName = it.activityInfo.packageName) }
            .distinctBy { it.packageName + "|" + it.label }
            .toList()
        cache = list
        Log.i("contralto.apps", "loaded ${list.size} launchable apps in ${Metrics.ms(System.nanoTime() - t0)} ms")
        return list
    }
}
