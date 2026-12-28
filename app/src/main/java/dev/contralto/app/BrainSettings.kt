package dev.contralto.app

import dev.contralto.core.brain.ImageSizing
import dev.contralto.core.brain.JsonMode
import dev.contralto.core.brain.LlamaServerCommand
import dev.contralto.core.brain.ModelPresets
import android.content.Context
import java.net.InetAddress
import java.net.URI

/** Brain endpoint settings (SharedPreferences). */
class BrainSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("brain", Context.MODE_PRIVATE)

    /**
     * One or more endpoints, separated by commas / whitespace / newlines, tried in order (failover).
     * Stored under the old key so an existing single URL keeps working.
     * An endpoint may end in "#<preset>" (ModelPresets: sico-gui-4b, qwen3vl-4b, sico-native, custom) to pick the
     * model profile, e.g. "http://192.168.1.10:8091/v1, http://127.0.0.1:8080/v1#sico-gui-4b" = a LAN server first,
     * an on-device llama-server as fallback (put the local one first to make it primary).
     * Empty (the default on a fresh install) = no brain: tier 0 only, nothing leaves the phone. An install that saved
     * endpoints keeps them (the stored value wins over the default).
     */
    var baseUrl: String
        get() = prefs.getString("baseUrl", DEFAULT_BASE_URL) ?: DEFAULT_BASE_URL
        set(v) = prefs.edit().putString("baseUrl", v.trim()).apply()

    /** [baseUrl] split into the ordered endpoint list (unvetted: callers apply [EndpointGuard]). */
    val endpoints: List<String> get() = parseEndpoints(baseUrl)
    var model: String
        get() = prefs.getString("model", DEFAULT_MODEL) ?: DEFAULT_MODEL
        set(v) = prefs.edit().putString("model", v.trim()).apply()
    var apiKey: String?
        get() = prefs.getString("apiKey", null)?.takeIf { it.isNotBlank() }
        set(v) = prefs.edit().putString("apiKey", v?.trim()).apply()
    /** Send a downscaled screenshot with each brain step (never for secure screens). */
    var vision: Boolean
        get() = prefs.getBoolean("vision", true)
        set(v) = prefs.edit().putBoolean("vision", v).apply()
    /** Long edge of the screenshot sent to the brain: 512 (default; 2.0 s cold vs 4.4 s at 768 on the test GPU server with -ngl 999, same accuracy in the eval) or 768. */
    var screenshotLongEdge: Int
        get() = prefs.getInt("screenshotLongEdge", DEFAULT_LONG_EDGE).let { if (it in LONG_EDGES) it else DEFAULT_LONG_EDGE }
        set(v) = prefs.edit().putInt("screenshotLongEdge", if (v in LONG_EDGES) v else DEFAULT_LONG_EDGE).apply()

    /** Tier-0 command plans (CommandPlanner). Turned off only by the debug op "plans:off", to measure the brain alone. */
    var plans: Boolean
        get() = prefs.getBoolean("plans", true)
        set(v) = prefs.edit().putBoolean("plans", v).apply()

    /** Debug-only test limits (HarnessLimits): the packages brain runs may act in; empty = off. Op "harness:<pkgs>|off". */
    var harness: Set<String>
        get() = prefs.getString("harness", "").orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
        set(v) = prefs.edit().putString("harness", v.joinToString(",")).apply()

    /** Screenshot sizing: "area" (same pixel budget for every screen shape, default) or "edge". Debug op "sizing:". */
    var screenshotSizing: ImageSizing.Mode
        get() = if (prefs.getString("screenshotSizing", "area") == "edge") ImageSizing.Mode.EDGE else ImageSizing.Mode.AREA
        set(v) = prefs.edit().putString("screenshotSizing", if (v == ImageSizing.Mode.EDGE) "edge" else "area").apply()

    /** On-device brain: skip it when available memory is below this (MB). Debug op "memfloor:<mb>". */
    var memoryFloorMb: Int
        get() = prefs.getInt("memoryFloorMb", 2048)
        set(v) = prefs.edit().putInt("memoryFloorMb", v.coerceIn(256, 16384)).apply()

    /** On-device brain: skip it when /proc/pressure/memory "some avg10" is above this (%). */
    var psiMax: Float
        get() = prefs.getFloat("psiMax", 10f)
        set(v) = prefs.edit().putFloat("psiMax", v.coerceIn(0f, 100f)).apply()

    /**
     * Command (Shizuku shell) that starts the on-device llama-server; empty = Contralto does not manage it (default).
     * Debug op "ondevicecmd:<command>|off". Contralto only ever stops the process it started.
     */
    var onDeviceStartCommand: String
        get() = prefs.getString("onDeviceStartCommand", "").orEmpty()
        set(v) = prefs.edit().putString("onDeviceStartCommand", v.trim()).apply()

    /**
     * contralto-managed on-device brain (OnDeviceBrainManager): when on, Contralto adds `http://127.0.0.1:<port>/v1#<preset>`
     * after the configured endpoints and starts the llama-server ([onDeviceBinary], [onDeviceModel]) through the
     * Shizuku shell when the remote ones are unreachable. Off by default; Contralto never downloads anything for it.
     */
    var onDeviceEnabled: Boolean
        get() = prefs.getBoolean("onDeviceEnabled", false)
        set(v) = prefs.edit().putBoolean("onDeviceEnabled", v).apply()

    /** ModelPresets id of the on-device model (prompt / format profile). */
    var onDevicePreset: String
        get() = prefs.getString("onDevicePreset", DEFAULT_ON_DEVICE_PRESET) ?: DEFAULT_ON_DEVICE_PRESET
        set(v) = prefs.edit().putString("onDevicePreset", ModelPresets.byId(v).id).apply()

    /** Absolute path of llama-server on the phone (readable / executable by the shell user), e.g. /data/local/tmp/…/bin/llama-server. */
    var onDeviceBinary: String
        get() = prefs.getString("onDeviceBinary", "").orEmpty()
        set(v) = prefs.edit().putString("onDeviceBinary", v.trim()).apply()

    /** Absolute path of the GGUF weights on the phone (the owner puts them there; Contralto does not download). */
    var onDeviceModel: String
        get() = prefs.getString("onDeviceModel", "").orEmpty()
        set(v) = prefs.edit().putString("onDeviceModel", v.trim()).apply()

    /** Absolute path of the model's image file (mmproj GGUF); empty (default) = the on-device model gets no screenshots. */
    var onDeviceMmproj: String
        get() = prefs.getString("onDeviceMmproj", "").orEmpty()
        set(v) = prefs.edit().putString("onDeviceMmproj", v.trim()).apply()

    /** 127.0.0.1 port of the managed server. */
    var onDevicePort: Int
        get() = prefs.getInt("onDevicePort", LlamaServerCommand.DEFAULT_PORT)
        set(v) = prefs.edit().putInt("onDevicePort", v.coerceIn(1024, 65535)).apply()

    /** Available memory needed before the managed server is started (MB): the owner's value, else the preset's ([loadFloorMb]). */
    var onDeviceLoadFloorMb: Int
        get() = loadFloorMb(prefs.getInt("onDeviceLoadFloorMb", 0), onDevicePreset, onDeviceMmproj.isNotBlank())
        set(v) = prefs.edit().putInt("onDeviceLoadFloorMb", v.coerceIn(MIN_LOAD_FLOOR_MB, MAX_LOAD_FLOOR_MB)).apply()

    /**
     * Output constraint for on-device (loopback) endpoints: llama-server `response_format` json_object (default),
     * the action schema, or none. Remote endpoints never get one. Debug op "ondevice:json=on|off|schema".
     */
    var onDeviceJson: JsonMode
        get() = JsonMode.parse(prefs.getString("onDeviceJson", null)) ?: JsonMode.OBJECT
        set(v) = prefs.edit().putString("onDeviceJson", v.name.lowercase()).apply()

    /** The managed endpoint (null when off): `http://127.0.0.1:<port>/v1#<preset>`. */
    val managedEndpoint: String? get() = if (onDeviceEnabled) managedEndpointUrl(onDevicePort, onDevicePreset) else null

    /** The command that starts the managed server: the debug override, else built from the paths (null = not set up). */
    val onDeviceCommand: String?
        get() = onDeviceStartCommand.ifBlank { null } ?: LlamaServerCommand.build(onDeviceBinary, onDeviceModel, onDevicePort, onDeviceMmproj)

    /**
     * TCP connect timeout for the brain endpoints (ms, default 3000). A Tailscale address with no VPN up is failed
     * before connecting at all. Debug op "connecttimeout:<ms>".
     */
    var connectTimeoutMs: Int
        get() = prefs.getInt("connectTimeoutMs", DEFAULT_CONNECT_TIMEOUT_MS)
        set(v) = prefs.edit().putInt("connectTimeoutMs", v.coerceIn(500, 30_000)).apply()

    /** Unload the on-device model after this many idle minutes. */
    var idleUnloadMin: Int
        get() = prefs.getInt("idleUnloadMin", 3)
        set(v) = prefs.edit().putInt("idleUnloadMin", v.coerceIn(1, 120)).apply()

    /** The plan level for commands naming several apps (goals + working memory). Debug op "goals:on|off". */
    var goals: Boolean
        get() = prefs.getBoolean("goals", true)
        set(v) = prefs.edit().putBoolean("goals", v).apply()

    /** Speak each remembered value before a later goal uses it (TTS only, never logged). Debug op "readback:on|off". */
    var readBack: Boolean
        get() = prefs.getBoolean("readBack", true)
        set(v) = prefs.edit().putBoolean("readBack", v).apply()

    /** Say what is being done while a command takes long ([dev.contralto.core.mode.Progress]). */
    var progress: Boolean
        get() = prefs.getBoolean("progress", true)
        set(v) = prefs.edit().putBoolean("progress", v).apply()

    companion object {
        /** No brain until the owner sets one (release audit 1.1: never a built-in server address). */
        const val DEFAULT_BASE_URL = ""
        const val DEFAULT_MODEL = "qwen3vl"
        const val DEFAULT_LONG_EDGE = 512
        val LONG_EDGES = setOf(512, 768)
        const val MAX_NODES = 80
        const val TIMEOUT_MS = 60_000L

        const val DEFAULT_CONNECT_TIMEOUT_MS = 3_000
        const val DEFAULT_ON_DEVICE_PRESET = "sico-gui-4b"
        /** Where the phone's on-device models are pushed (adb), for `ondevice:model=<preset id>`. */
        const val ON_DEVICE_MODEL_DIR = "/data/local/tmp/koe-m1/models"
        /** Earlier defaults, which the settings screen saved with every save: not a choice of the owner. */
        private val OLD_DEFAULT_LOAD_FLOORS_MB = setOf(3500, 5120)
        const val MIN_LOAD_FLOOR_MB = 1024
        const val MAX_LOAD_FLOOR_MB = 11264

        /** The image encoder needs about this much more memory on the HTP. */
        const val IMAGE_LOAD_FLOOR_MB = 1000

        /** [stored] (0 = never set) when the owner chose it, else what [preset]'s model needs, with its image file or not. */
        fun loadFloorMb(stored: Int, preset: String, images: Boolean = false): Int =
            if (stored <= 0 || stored in OLD_DEFAULT_LOAD_FLOORS_MB) ModelPresets.byId(preset).loadFloorMb + (if (images) IMAGE_LOAD_FLOOR_MB else 0)
            else stored

        fun managedEndpointUrl(port: Int, preset: String): String = "http://127.0.0.1:$port/v1#${ModelPresets.byId(preset).id}"

        fun parseEndpoints(text: String): List<String> =
            text.split(',', ' ', '\n', '\t', ';').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
    }
}

/**
 * NETWORK PRIVACY: Contralto sends screen content only to the configured brain endpoint, and that endpoint must be on the
 * phone, the home network or the owner's tailnet. This guard is the single gate for it (the ChatGPT plan, which the owner
 * signs in to, has its own client and gate: OpenAiGuard):
 *  - [isLocal]: the configured URL's host is loopback / localhost, RFC1918 private (10/8, 172.16/12, 192.168/16),
 *    CGNAT 100.64.0.0/10 (Tailscale), IPv6 loopback or unique-local fc00::/7 (Tailscale's fd7a:115c:a1e0::/48), or a
 *    MagicDNS name *.ts.net. Nothing else (no *.local: mDNS names are not checked by Android and any DNS could map
 *    them anywhere).
 *  - [guard]: every connection of the brain's HTTP client is checked again — a host name must RESOLVE only to such
 *    addresses (a *.ts.net name pointed at a public IP is refused), redirects are not followed, and each request URL
 *    passes [isLocal] (so a redirect or a rewritten URL cannot leave).
 * network_security_config.xml permits cleartext in general because Android's XML cannot express address ranges
 * (only fixed host names); the ranges are enforced here instead. HTTP inside a tailnet is encrypted by WireGuard;
 * on a LAN it is not (the settings screen says so).
 */
object EndpointGuard {
    fun isLocal(url: String): Boolean {
        val host = runCatching { URI(url).host }.getOrNull()?.lowercase()?.trimEnd('.') ?: return false
        if (host == "localhost" || (host.endsWith(".ts.net") && host.length > ".ts.net".length)) return true
        val literal = literalAddress(host) ?: return false
        return isLocalAddress(literal)
    }

    /** An address Contralto may connect to (see the class doc). */
    fun isLocalAddress(a: InetAddress): Boolean {
        val b = a.address
        return when (b.size) {
            4 -> {
                val x = b[0].toInt() and 0xff; val y = b[1].toInt() and 0xff
                x == 127 || x == 10 || (x == 172 && y in 16..31) || (x == 192 && y == 168) || (x == 100 && y in 64..127)
            }
            16 -> a.isLoopbackAddress || (b[0].toInt() and 0xfe) == 0xfc
            else -> false
        }
    }

    /** IPv4 dotted quad / bracketed IPv6 literal → address without any DNS lookup; null for a host name. */
    private fun literalAddress(host: String): InetAddress? {
        if (host.startsWith("[")) {
            val v6 = host.trim('[', ']')
            if (!v6.contains(':') || !v6.all { it.isLetterOrDigit() || it == ':' || it == '.' || it == '%' }) return null
            return runCatching { InetAddress.getByName(v6) }.getOrNull()
        }
        val parts = host.split('.')
        if (parts.size != 4 || parts.any { p -> p.isEmpty() || p.length > 3 || !p.all { it.isDigit() } || p.toInt() > 255 }) return null
        return InetAddress.getByAddress(parts.map { it.toInt().toByte() }.toByteArray())
    }

    /** The checks of [guard] on one host's resolved addresses (refused: none left → UnknownHostException). */
    fun vetResolved(host: String, addresses: List<InetAddress>): List<InetAddress> {
        val ok = addresses.filter { isLocalAddress(it) }
        if (ok.isEmpty()) throw java.net.UnknownHostException("$host: not a phone / LAN / Tailscale address")
        return ok
    }

    /** [b] with Contralto's network rules: local-only DNS answers, no redirects, every request URL checked. */
    fun guard(b: okhttp3.OkHttpClient.Builder): okhttp3.OkHttpClient.Builder = b
        .dns(object : okhttp3.Dns { override fun lookup(hostname: String) = vetResolved(hostname, okhttp3.Dns.SYSTEM.lookup(hostname)) })
        .followRedirects(false).followSslRedirects(false)
        .addInterceptor { chain ->
            val url = chain.request().url.toString()
            if (!isLocal(url)) throw java.io.IOException("refused: not a phone / LAN / Tailscale endpoint")
            chain.proceed(chain.request())
        }
}
