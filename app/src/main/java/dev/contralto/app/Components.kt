package dev.contralto.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.util.Log
import dev.contralto.app.voice.Speaker
import dev.contralto.app.voice.VoiceInput
import dev.contralto.app.voice.VoiceListener
import dev.contralto.core.Action
import dev.contralto.core.AppEntry
import dev.contralto.core.Brain
import dev.contralto.core.RecipeCache
import dev.contralto.core.Resolver
import dev.contralto.core.SafetyPolicy
import dev.contralto.core.ScreenSnapshot
import dev.contralto.core.Verdict
import dev.contralto.core.voice.StopWords
import dev.contralto.core.brain.BrainConfig
import dev.contralto.core.brain.FailoverBrain
import dev.contralto.core.brain.FallbackOrder
import dev.contralto.core.brain.Tailnet
import dev.contralto.core.brain.ModelPresets
import dev.contralto.core.brain.OpenAiBrain
import dev.contralto.core.cache.FileRecipeCache
import dev.contralto.core.i18n.Lang
import dev.contralto.core.i18n.LangDetect
import dev.contralto.core.i18n.Messages
import dev.contralto.core.rules.AppChoice
import dev.contralto.core.rules.CommandText
import dev.contralto.core.rules.RuleResolver
import dev.contralto.core.safety.DefaultSafetyPolicy
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import okhttp3.OkHttpClient
import kotlin.coroutines.resume

/**
 * All wiring between the app and the core components lives here.
 * Swap implementations in this file only.
 */
object Components {
    private const val TAG = "contralto.components"
    /** The plan's endpoint name (logs, metrics). */
    const val CHATGPT = "chatgpt"

    /** Tier 0; [langOf] decides each command's language (LangSettings.decide), Japanese when not wired. */
    fun resolver(langOf: (String) -> Lang = LangDetect.fixed(Lang.JA)): Resolver = RuleResolver(langOf)

    /** DefaultSafetyPolicy needs app labels for its block list; rebuilt when the app list changes. */
    fun safetyPolicy(apps: () -> List<AppEntry>, harness: () -> Set<String> = { emptySet() }): SafetyPolicy = object : SafetyPolicy {
        private var known: List<AppEntry>? = null
        private var policy = DefaultSafetyPolicy()
        override fun check(action: Action, screen: ScreenSnapshot): Verdict {
            val list = apps()
            val p = synchronized(this) {
                if (list !== known) { policy = DefaultSafetyPolicy(knownApps = list); known = list }
                policy
            }
            // Debug-only test limits for brain runs on a personal phone (empty = off).
            val h = harness()
            return if (h.isEmpty()) p.check(action, screen) else dev.contralto.core.safety.HarnessLimits(p, h).check(action, screen)
        }
    }

    fun recipeCache(context: Context): RecipeCache = FileRecipeCache(File(context.filesDir, "recipes.json")).also { recipes = it }
    /** The running service's cache (debug op "forgetrecipe:<command>"). */
    @Volatile var recipes: FileRecipeCache? = null
        private set

    private var brainKey: String? = null
    private var brain: Brain? = null

    /**
     * The ONLY place a network client is created, but for the ChatGPT plan's (OpenAiGuard). Every configured endpoint must pass [EndpointGuard]
     * (phone / LAN / Tailscale only); refused ones are dropped, and with none left there is no brain (null).
     * Several endpoints are tried in order with failover ([FailoverBrain], dead for 60 s after a failure).
     * OpenAiBrain applies BrainConfig.timeoutMs to call/read/write itself, so the shared client needs no tuning.
     */
    @Synchronized
    fun brain(
        settings: BrainSettings,
        onDevice: dev.contralto.app.brain.OnDeviceSupport? = null,
        onSkip: (endpoint: String, reason: String) -> Unit = { _, _ -> },
        onSkipServed: (reason: String) -> Unit = {},
        /** Some network with TRANSPORT_VPN is up (Tailscale); null = unknown (always try). */
        vpnUp: (() -> Boolean)? = null,
        /** The owner's ChatGPT plan: first in line while it is switched on. Its own client and gate (OpenAiGuard). */
        chatGpt: dev.contralto.app.chatgpt.ChatGpt? = null,
        /** Who answered ([CHATGPT], "server" or "phone"), and why not the plan. */
        onServed: (provider: String, trouble: dev.contralto.core.chatgpt.PlanTrouble?) -> Unit = { _, _ -> },
    ): Brain? {
        val all = settings.endpoints
        val vetted = all.filter { EndpointGuard.isLocal(it) }
        if (vetted.size < all.size) Log.w(TAG, "brain endpoints refused (not local/Tailscale): ${all.size - vetted.size}")
        // Remote (configured) first, Contralto's on-device server last: it is started only when the others fail.
        val managed = if (onDevice != null) settings.managedEndpoint?.takeIf { settings.onDeviceCommand != null } else null
        val urls = FallbackOrder.endpoints(vetted, managed)
        val gpt = chatGpt?.takeIf { it.on }
        if (urls.isEmpty() && gpt == null) return null
        val key = "${gpt != null}|${urls.joinToString(",")}|${settings.model}|${settings.apiKey?.hashCode()}|${settings.onDeviceCommand?.hashCode()}|${onDevice != null}|${settings.connectTimeoutMs}|${vpnUp != null}|${settings.onDeviceJson}"
        if (key != brainKey) {
            val client = EndpointGuard.guard(OkHttpClient.Builder()).build()
            val first = listOfNotNull(gpt?.let { g ->
                FailoverBrain.Endpoint(CHATGPT, dev.contralto.core.chatgpt.ChatGptBrain(g.plan), pass = g.plan::unready)
            })
            brain = FailoverBrain(first + urls.map { url ->
                // "#preset" picks the model profile (ModelPresets); no fragment = the default, unchanged config.
                val (base, preset) = ModelPresets.forEndpoint(url)
                val isManaged = onDevice != null && onDevice.isManaged(base)
                val config = preset.configure(BrainConfig(
                    baseUrl = base, model = settings.model, apiKey = settings.apiKey,
                    timeoutMs = BrainSettings.TIMEOUT_MS, slotId = null, maxNodes = BrainSettings.MAX_NODES,
                    connectTimeoutMs = settings.connectTimeoutMs.toLong(),
                ))
                // On this phone (127.0.0.1): gated (memory / heat), loaded on use, unloaded when idle or on memory pressure.
                val local = onDevice != null && dev.contralto.app.brain.isOnDevice(url)
                // On-device: one grammar-constrained JSON object, short budget, thinking off (the remote brain is unchanged).
                val tuned = if (local) config.onDevice(settings.onDeviceJson) else config
                // Contralto's own server sees screenshots only with an image file (mmproj: ~1 GB more shared memory on HTP).
                val sees = !isManaged || dev.contralto.core.brain.LlamaServerCommand.readsImages(settings.onDeviceCommand)
                val http: Brain = OpenAiBrain(if (sees) tuned else tuned.copy(useVision = false), client)
                if (!local) {
                    // A Tailscale address (100.64/10, *.ts.net) with no VPN up cannot connect: fail it without trying.
                    val reachable = if (vpnUp != null && Tailnet.needsTailnet(base)) vpnUp else null
                    return@map FailoverBrain.Endpoint(url, http, reachable = reachable, probe = { probe(client, base, settings.connectTimeoutMs.toLong()) })
                }
                val od = onDevice!!
                val b = if (isManaged) dev.contralto.core.brain.OnDeviceBrain(http, od.manager, od.manager::touch)
                    else dev.contralto.core.brain.OnDeviceBrain(http, od.runtimeFor(base)) {}
                FailoverBrain.Endpoint(url, b, onDevice = true, gate = od.gateFor(base))
            }, onSkip = onSkip, onSkipServed = onSkipServed, onServed = { name, passed ->
                val provider = if (name == CHATGPT) CHATGPT else if (dev.contralto.app.brain.isOnDevice(name)) "phone" else "server"
                onServed(provider, (passed as? dev.contralto.core.chatgpt.PlanException)?.trouble)
            })
            brainKey = key
        }
        return brain
    }

    /**
     * The remote TTS server's HTTP client (docs/tts-server.md): the same [EndpointGuard] rules as the brain (phone /
     * LAN / Tailscale only, local DNS answers only, no redirects). Speaker also checks the URL before each use. The
     * first-audio deadline is RemoteSpeech's; these timeouts only bound a dead socket.
     */
    val ttsHttp: OkHttpClient by lazy {
        EndpointGuard.guard(OkHttpClient.Builder())
            .connectTimeout(3, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(10, java.util.concurrent.TimeUnit.SECONDS)
            .build()
    }

    /**
     * Questions about mail and calendar: the ChatGPT plan while it is switched on, then [serverAskModel]. [apps]: the mail
     * and calendar apps whose text is sent.
     */
    fun askModel(settings: BrainSettings, vpnUp: () -> Boolean, chatGpt: dev.contralto.app.chatgpt.ChatGpt?, apps: () -> Set<String>,
                 onServed: (provider: String, trouble: dev.contralto.core.chatgpt.PlanTrouble?) -> Unit): dev.contralto.core.ask.AskModel? {
        val server = serverAskModel(settings, vpnUp)
        val gpt = chatGpt?.takeIf { it.on } ?: return server
        if (server == null && gpt.plan.unready() != null) return null
        return dev.contralto.core.chatgpt.ChatGptAskModel(gpt.plan, apps, server) { plan, trouble -> onServed(if (plan) CHATGPT else "server", trouble) }
    }

    /**
     * The chat client for questions about mail and calendar: only the remote servers the owner configured (EndpointGuard,
     * never this phone's own model), or null when there is none or none can be reached without the VPN.
     */
    private fun serverAskModel(settings: BrainSettings, vpnUp: () -> Boolean): dev.contralto.core.ask.AskModel? {
        val remote = settings.endpoints.filter { EndpointGuard.isLocal(it) && !dev.contralto.app.brain.isOnDevice(it) }.mapNotNull { url ->
            val (base, preset) = ModelPresets.forEndpoint(url)
            if (isThisPhone(base) || (Tailnet.needsTailnet(base) && !vpnUp())) return@mapNotNull null
            dev.contralto.core.ask.AskEndpoint(base, settings.model, settings.apiKey, preset.configure(BrainConfig(base, settings.model)).thinking)
        }
        if (remote.isEmpty()) return null
        val client = EndpointGuard.guard(OkHttpClient.Builder())
            .connectTimeout(settings.connectTimeoutMs.toLong(), java.util.concurrent.TimeUnit.MILLISECONDS)
            .readTimeout(60, java.util.concurrent.TimeUnit.SECONDS).callTimeout(60, java.util.concurrent.TimeUnit.SECONDS).build()
        return dev.contralto.core.ask.HttpAskModel(client, remote)
    }

    /** The host is one of this phone's own addresses (its LAN or Tailscale address, not only 127.0.0.1). */
    private fun isThisPhone(base: String): Boolean = runCatching {
        val host = java.net.URI(base).host.trim('[', ']')
        java.net.NetworkInterface.getNetworkInterfaces().asSequence().flatMap { it.inetAddresses.asSequence() }
            .any { it.hostAddress?.substringBefore('%').equals(host, ignoreCase = true) }
    }.getOrDefault(false)

    /** The network changed: probe the brain endpoints marked dead (they answer again → used again at once). */
    suspend fun reprobeBrain(): Int = (synchronized(this) { brain } as? FailoverBrain)?.reprobe() ?: 0

    /** GET <base>/models with short timeouts; any HTTP answer = the server is reachable. No screen content. */
    private suspend fun probe(client: OkHttpClient, base: String, connectMs: Long): Boolean =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            val c = client.newBuilder().connectTimeout(connectMs, java.util.concurrent.TimeUnit.MILLISECONDS)
                .readTimeout(3, java.util.concurrent.TimeUnit.SECONDS).callTimeout(6, java.util.concurrent.TimeUnit.SECONDS).build()
            runCatching { c.newCall(okhttp3.Request.Builder().url(base.trimEnd('/') + "/models").build()).execute().use { true } }.getOrDefault(false)
        }

    /** Persisted in SharedPreferences, keyed by CommandText.commandKey (local only); value = end screen signature. */
    fun multiStepCommands(context: Context): MultiStepCommands = object : MultiStepCommands {
        private val prefs = context.applicationContext.getSharedPreferences("recipes_multistep2", Context.MODE_PRIVATE)
        override fun contains(command: String) = prefs.contains(CommandText.commandKey(command))
        override fun add(command: String, endSignature: String?) {
            prefs.edit().putString(CommandText.commandKey(command), endSignature.orEmpty()).apply()
        }
        override fun endSignature(command: String): String? =
            prefs.getString(CommandText.commandKey(command), null)?.takeIf { it.isNotEmpty() }
    }

    /**
     * The voice for Contralto's language setting (on-device voices only: Speaker picks an offline one). Japanese is the
     * speaker Contralto always had. When the engine has no voice for another language, the Japanese voice is used instead
     * ([onReplace] receives it) and a note is shown.
     */
    fun speaker(context: Context): Speaker {
        val lang = LangSettings(context).lang
        if (lang == Lang.JA) return followCommandLanguage(Speaker(context))
        val s = followCommandLanguage(Speaker(context, LangSettings.ttsLocale(lang)))
        // The service hands this instance to the chooser / confirmer and sets its caption hooks, so it is never
        // replaced: with no voice for the setting's language Contralto shows a note (and the volume-0 captions still work).
        s.onReady = { ok ->
            if (!ok) {
                Log.w(TAG, "no TTS voice for ${lang.speechTag} (${s.statusMessage})")
                ContraltoStatus.post(Messages.of(lang).voiceFallback(lang))
            }
        }
        return s
    }

    /**
     * Each reply is read in the voice of the running command's language (CommandLang). A Japanese command on the
     * Japanese voice changes nothing. With no offline voice for the language, the current voice reads it and a note
     * is shown once.
     */
    private fun followCommandLanguage(s: Speaker): Speaker = s.apply {
        languageOf = { LangSettings.ttsLocale(CommandLang.current) }
        onLanguageMissing = { l ->
            Lang.fromTag(l.toLanguageTag())?.let { lang ->
                Log.w(TAG, "no offline TTS voice for ${l.toLanguageTag()}")
                ContraltoStatus.post(Messages.of(lang).voiceFallback(lang))
            }
        }
    }

    /** The recognizer for Contralto's language setting; MainActivity checks the on-device model before listening. */
    fun voiceInput(context: Context): VoiceInput = VoiceInput(context, language = LangSettings(context).lang.speechTag)

    /** Confirmation over voice: Speaker asks, the next utterance must be a clear yes. */
    fun confirmer(context: Context, speaker: Speaker, onStopWord: () -> Unit): Confirmer =
        VoiceConfirmer(context.applicationContext, speaker, onStopWord)

    /** "Which app?" by voice (index or word, up to two tries) or by a tap on [overlay]; whichever comes first. */
    /** Asks [question] (spoken, a prompt) and returns the owner's spoken answer, or null (no answer / no microphone). */
    fun asker(context: Context, speaker: Speaker, onStopWord: () -> Unit): suspend (String) -> String? = { question ->
        val ctx = context.applicationContext
        withContext(Dispatchers.Main) { speaker.speak(question, prompt = true) }
        try {
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) null
            else {
                awaitSpeech(speaker)
                var stopped = false
                withTimeoutOrNull(8_000) { listenOnce(ctx) { stopped = true } }.also { if (stopped) onStopWord() }
            }
        } finally {
            withContext(NonCancellable + Dispatchers.Main) { speaker.promptDone() }
        }
    }

    fun chooser(context: Context, speaker: Speaker, overlay: ChoiceOverlay?, onStopWord: () -> Unit): Chooser =
        VoiceChooser(context.applicationContext, speaker, overlay, onStopWord)
}

private class VoiceChooser(
    private val ctx: Context,
    private val speaker: Speaker,
    private val overlay: ChoiceOverlay?,
    private val onStopWord: () -> Unit,
) : Chooser {
    override suspend fun choose(question: AppChoice.Question): AppChoice.Answer = coroutineScope {
        val result = CompletableDeferred<AppChoice.Answer>()
        ChoiceInbox.pending = { text -> result.complete(AppChoice.parseAnswer(text, question)) }
        overlay?.show(question.candidates.indices.map { question.candidates[it].label + if (CommandLang.current == dev.contralto.core.i18n.Lang.EN) " (${question.hints[it]})" else "（${question.hints[it]}）" }) { i ->
            result.complete(AppChoice.Answer.Pick(i))
        }
        val voice = launch {
            withContext(Dispatchers.Main) { speaker.speak(AppChoice.question(question, CommandLang.current), prompt = true) }
            awaitSpeech(speaker)
            if (ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return@launch
            repeat(2) { attempt ->
                var stopped = false
                val text = withTimeoutOrNull(8_000) { listenOnce(ctx) { stopped = true } }
                if (stopped) { onStopWord(); result.complete(AppChoice.Answer.Cancel); return@launch }
                val a = text?.let { AppChoice.parseAnswer(it, question) } ?: AppChoice.Answer.Unclear
                if (a !is AppChoice.Answer.Unclear || attempt == 1) { result.complete(a); return@launch }
                withContext(Dispatchers.Main) { speaker.speak(Messages.of(CommandLang.current).answerByNumber, prompt = true) }
                awaitSpeech(speaker)
            }
        }
        try {
            withTimeoutOrNull(30_000) { result.await() } ?: AppChoice.Answer.Unclear
        } finally {
            ChoiceInbox.pending = null
            voice.cancel()
            overlay?.hide()
            withContext(NonCancellable + Dispatchers.Main) { speaker.promptDone() }
        }
    }
}

/** Debug entry to a pending yes / no confirmation (op confirm:<answer>), for testing without a microphone. */
object ConfirmInbox {
    @Volatile var pending: ((String) -> Unit)? = null
    fun answer(text: String): Boolean = pending?.let { it(text); true } ?: false
}

/** Debug entry to a pending "which app?" question (op choose:<answer>), for testing without a microphone. */
object ChoiceInbox {
    @Volatile var pending: ((String) -> Unit)? = null
    fun answer(text: String): Boolean = pending?.let { it(text); true } ?: false
}

/** Waits for TTS to start (≤1.5 s) and finish (≤10 s) so the microphone does not hear Contralto itself. */
private suspend fun awaitSpeech(speaker: Speaker) {
    withTimeoutOrNull(1500) { while (!withContext(Dispatchers.Main) { speaker.isSpeaking() }) delay(30) }
    withTimeoutOrNull(10_000) { while (withContext(Dispatchers.Main) { speaker.isSpeaking() }) delay(50) }
}

/** One utterance (final text), or null on error / stop word ([onStop] is called for a stop word). */
private suspend fun listenOnce(ctx: Context, onStop: () -> Unit): String? = withContext(Dispatchers.Main) {
    val input = VoiceInput(ctx, language = CommandLang.current.speechTag)
    try {
        suspendCancellableCoroutine { cont ->
            cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { input.cancel() } }
            input.start(object : VoiceListener {
                override fun onPartial(text: String) {}
                override fun onFinal(text: String, latencyMs: Long) { if (cont.isActive) cont.resume(text) }
                override fun onStopWord() { onStop(); if (cont.isActive) cont.resume(null) }
                override fun onError(code: Int, message: String) { if (cont.isActive) cont.resume(null) }
            })
        }
    } finally {
        input.destroy()
    }
}

private class VoiceConfirmer(
    private val ctx: Context,
    private val speaker: Speaker,
    private val onStopWord: () -> Unit,
) : Confirmer {
    override suspend fun confirm(question: String): Boolean {
        val mic = ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        if (!mic) Log.w("contralto.confirm", "RECORD_AUDIO not granted: only a debug answer (op confirm:) can say yes")
        val debug = kotlinx.coroutines.CompletableDeferred<String>()
        ConfirmInbox.pending = { t -> debug.complete(t) }
        try {
            withContext(Dispatchers.Main) { speaker.speak(question + Messages.of(CommandLang.current).answerYesNo, prompt = true) }
            // Wait for TTS to start (≤1.5 s) and finish so we don't hear ourselves: 10 s, longer for a message read out in full.
            withTimeoutOrNull(1500) { while (!withContext(Dispatchers.Main) { speaker.isSpeaking() }) delay(30) }
            withTimeoutOrNull((question.length * 250L).coerceIn(10_000, 120_000)) { while (withContext(Dispatchers.Main) { speaker.isSpeaking() }) delay(50) }
            val answer = if (debug.isCompleted) debug.await() else withTimeoutOrNull(8_000) {
                kotlinx.coroutines.coroutineScope {
                    val heard = async { if (mic) listenOnce() else kotlinx.coroutines.awaitCancellation() }
                    kotlinx.coroutines.selects.select<String?> {
                        heard.onAwait { it }
                        debug.onAwait { it }
                    }.also { heard.cancel() }
                }
            }
            val yes = answer != null && StopWords.isYes(answer)
            Log.i("contralto.confirm", "answer received=${answer != null} yes=$yes")
            return yes
        } finally {
            ConfirmInbox.pending = null
            withContext(NonCancellable + Dispatchers.Main) { speaker.promptDone() }
        }
    }

    private suspend fun listenOnce(): String? = withContext(Dispatchers.Main) {
        val input = VoiceInput(ctx, language = CommandLang.current.speechTag)
        try {
            suspendCancellableCoroutine { cont ->
                cont.invokeOnCancellation { Handler(Looper.getMainLooper()).post { input.cancel() } }
                input.start(object : VoiceListener {
                    override fun onPartial(text: String) {}
                    override fun onFinal(text: String, latencyMs: Long) { if (cont.isActive) cont.resume(text) }
                    override fun onStopWord() { onStopWord(); if (cont.isActive) cont.resume(null) }
                    override fun onError(code: Int, message: String) { if (cont.isActive) cont.resume(null) }
                })
            }
        } finally {
            input.destroy()
        }
    }
}
