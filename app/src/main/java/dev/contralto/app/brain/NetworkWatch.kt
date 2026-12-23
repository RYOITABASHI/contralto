package dev.contralto.app.brain

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper

/**
 * Network state for the brain: [vpnUp] (some network has TRANSPORT_VPN, i.e. Tailscale may be up) and a debounced
 * [onChange] when the default network appears, goes or changes its capabilities (Tailscale on/off, Wi-Fi <-> mobile).
 */
class NetworkWatch(context: Context, private val onChange: () -> Unit) {
    private val cm = context.applicationContext.getSystemService(ConnectivityManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val fire = Runnable { onChange() }
    @Volatile private var registered = false
    @Volatile private var lastVpn: Boolean? = null

    @Suppress("DEPRECATION") // allNetworks: the only way to see a VPN that is not the default network
    fun vpnUp(): Boolean = runCatching {
        cm.allNetworks.any { cm.getNetworkCapabilities(it)?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true }
    }.getOrDefault(true) // unknown: do not fail anything early

    private val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = changed()
        override fun onLost(network: Network) = changed()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
            // Capabilities change often (signal strength); only a VPN appearing / going counts here.
            val vpn = vpnUp()
            if (vpn != lastVpn) { lastVpn = vpn; changed() }
        }
    }

    private fun changed() {
        main.removeCallbacks(fire)
        main.postDelayed(fire, DEBOUNCE_MS)
    }

    fun start() {
        if (registered) return
        lastVpn = vpnUp()
        registered = runCatching { cm.registerDefaultNetworkCallback(callback) }.isSuccess
    }

    fun stop() {
        main.removeCallbacks(fire)
        if (registered) runCatching { cm.unregisterNetworkCallback(callback) }
        registered = false
    }

    private companion object { const val DEBOUNCE_MS = 1_500L }
}
