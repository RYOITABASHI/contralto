package dev.contralto.app.bg

import android.os.Bundle
import android.util.Log
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuProvider

/**
 * ShizukuProvider in its own small process (android:process=":shizuku" in the manifest), the library's multi-process
 * setup: the Shizuku server pushes its binder here (at its start, also after a restart, and when the app's uid starts);
 * the provider then broadcasts it to the app's other processes (BINDER_RECEIVED) and hands it out on getBinder.
 * The main process never hosts the provider, so it can always ask for the binder again (see [ShizukuShell.ensureBinder]).
 */
class ContraltoShizukuProvider : ShizukuProvider() {
    override fun onCreate(): Boolean {
        enableMultiProcessSupport(true)
        Log.i(TAG, "provider: :shizuku process up (pid ${android.os.Process.myPid()})")
        return super.onCreate()
    }

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle? {
        if (method == METHOD_SEND_BINDER) Log.i(TAG, "provider: binder pushed by the Shizuku server")
        val reply = super.call(method, arg, extras)
        if (method == METHOD_GET_BINDER && reply == null) {
            Log.i(TAG, "provider: getBinder, none held (alive=${runCatching { Shizuku.pingBinder() }.getOrDefault(false)})")
        }
        return reply
    }

    private companion object { const val TAG = "contralto.shizuku" }
}
