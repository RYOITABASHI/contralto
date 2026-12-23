package dev.contralto.app

import android.os.Handler
import android.os.Looper

/** Tiny main-thread status bus between the service and MainActivity. */
object ContraltoStatus {
    private val main = Handler(Looper.getMainLooper())
    /** Null until the first command (MainActivity shows R.string.status_none). */
    @Volatile var last: String? = null
        private set
    var listener: ((String) -> Unit)? = null

    fun post(text: String) {
        last = text
        main.post { listener?.invoke(text) }
    }
}
