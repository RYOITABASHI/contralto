package dev.contralto.app.wake

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioRecordingConfiguration
import android.media.MediaRecorder
import android.media.ToneGenerator
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Log
import dev.contralto.app.BuildConfig
import dev.contralto.app.ContraltoAccessibilityService
import dev.contralto.app.LangSettings
import dev.contralto.app.MainActivity
import dev.contralto.app.R
import dev.contralto.app.uiString
import dev.contralto.core.wake.WakeGate
import dev.contralto.core.wake.WakePipeline
import dev.contralto.core.wake.WakePolicy
import dev.contralto.core.wake.WakeScorer
import dev.contralto.core.wake.WakeStream
import java.util.concurrent.Executors

/**
 * Always-on wake word (opt-in, off by default): a foreground service of type microphone. Reads 16 kHz PCM in 80 ms
 * chunks, gates silence ([WakeStream]), scores with the on-device detector and, on a detection, releases the microphone,
 * chimes, and asks the accessibility service to listen for one command with the existing on-device recognizer.
 * Pause rules: [WakePolicy]. Audio never leaves this process and is never stored.
 *
 * Android shows its green microphone indicator for the whole time this service records; that cannot be avoided by a
 * non-system app (docs/wakeword.md §0).
 */
class WakeService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "contralto-wake").apply { priority = Thread.MAX_PRIORITY } }
    @Volatile private var running = false
    /** Bumped by [reload]: a recording loop of an older generation ends at its next read. */
    @Volatile private var generation = 0
    private var callbackRegistered = false
    private var foreground = false
    @Volatile private var silenced = false
    @Volatile private var lastState: WakePolicy.State? = null
    @Volatile private var recorder: AudioRecord? = null
    private var detector: WakeDetector? = null
    private var phraseText: String = ""

    private val audio by lazy { getSystemService(AudioManager::class.java) }
    private val power by lazy { getSystemService(PowerManager::class.java) }
    private val battery by lazy { getSystemService(BatteryManager::class.java) }

    private val recordingCallback = object : AudioManager.AudioRecordingCallback() {
        override fun onRecordingConfigChanged(configs: MutableList<AudioRecordingConfiguration>) {
            val id = recorder?.audioSessionId ?: return
            silenced = configs.firstOrNull { it.clientAudioSessionId == id }?.isClientSilenced == true
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        instance = this
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            WakeSettings(this).enabled = false
            stopSelf()
            return START_NOT_STICKY
        }
        ensureChannel(this)
        try {
            startForeground(NOTIF_ID, notification(uiString(R.string.wake_notif_starting)),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
            foreground = true
        } catch (e: Exception) { // ForegroundServiceStartNotAllowedException / SecurityException (no while-in-use)
            Log.w(TAG, "microphone FGS not allowed here: ${e.javaClass.simpleName}")
            postAskToStart(this)
            stopSelf()
            return START_NOT_STICKY
        }
        if (!running) start()
        return START_NOT_STICKY // a background restart would not be allowed to use the microphone
    }

    /**
     * Main thread. Re-reads the settings (phrase, sensitivity) and restarts listening with a fresh detector without
     * leaving the foreground state: the old loop ends at its next read, then (same single worker thread) the old
     * detector is closed and the new loop starts.
     */
    private fun reloadNow() {
        if (!foreground) return // not started yet: onStartCommand reads the new settings itself
        generation++
        val old = detector
        detector = null
        if (old != null) worker.execute { runCatching { old.close() } }
        start()
    }

    private val stopLater = Runnable { stopSelf() }

    private fun start() {
        main.removeCallbacks(stopLater) // a reload with a usable phrase cancels the pending stop
        val settings = WakeSettings(this)
        when (val r = WakeDetectors.open(this, settings.phraseId, LangSettings(this).lang.speechTag.substringBefore('-'))) {
            is WakeDetectors.Result.Unavailable -> {
                Log.w(TAG, "detector unavailable: ${r.why} ${r.detail}")
                lastUnavailable = r.why
                running = false
                notifyText(uiString(R.string.wake_notif_unavailable))
                main.postDelayed(stopLater, 5_000)
                return
            }
            is WakeDetectors.Result.Ok -> {
                detector = r.detector
                phraseText = r.phrase.text
                lastUnavailable = null
                val scorer = WakeScorer(r.phrase.thresholds.of(settings.sensitivity), minFrames = 1)
                running = true
                if (!callbackRegistered) { audio.registerAudioRecordingCallback(recordingCallback, main); callbackRegistered = true }
                val det = r.detector
                val gen = generation
                worker.execute { loop(settings, scorer, det, gen) }
            }
        }
    }

    // ------------------------------------------------------------------ recording loop (worker thread)

    private fun signals(settings: WakeSettings): WakePolicy.Signals {
        val svc = ContraltoAccessibilityService.instance
        return WakePolicy.Signals(
            audioMode = when (audio.mode) {
                AudioManager.MODE_NORMAL -> WakePolicy.AudioMode.NORMAL
                AudioManager.MODE_RINGTONE -> WakePolicy.AudioMode.RINGTONE
                AudioManager.MODE_IN_CALL -> WakePolicy.AudioMode.IN_CALL
                AudioManager.MODE_IN_COMMUNICATION -> WakePolicy.AudioMode.IN_COMMUNICATION
                AudioManager.MODE_CALL_SCREENING -> WakePolicy.AudioMode.CALL_SCREENING
                AudioManager.MODE_CALL_REDIRECT -> WakePolicy.AudioMode.CALL_REDIRECT
                else -> WakePolicy.AudioMode.OTHER
            },
            selfSpeaking = svc?.speaking(settings.talkOver) == true,
            selfBusy = svc?.deaf(settings.talkOver) == true,
            enrolling = enrolling,
            silenced = silenced,
            screenOn = power.isInteractive,
            listenWithScreenOff = settings.listenWithScreenOff,
            powerSave = power.isPowerSaveMode,
            batteryPercent = battery.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY).takeIf { it in 0..100 } ?: 100,
            driving = dev.contralto.app.DrivingContext.navigating,
        )
    }

    private fun alive(gen: Int) = running && gen == generation

    private fun loop(settings: WakeSettings, scorer: WakeScorer, det: WakeDetector, gen: Int) {
        if (!alive(gen)) return // superseded before it ran (two quick reloads); reloadNow closes det
        val diag = if (BuildConfig.DEBUG) WakeDiag(scorer.threshold) else null
        val stream = WakeStream(scorer) { c -> det.score(c).also { diag?.score(it) } }
        val chunk = ShortArray(WakePipeline.CHUNK_SAMPLES)
        var resumeAt = 0L
        var lastCheck = 0L
        var state: WakePolicy.State = WakePolicy.State.Listening
        publish(state) // the (possibly new) phrase in the notification
        while (alive(gen)) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastCheck >= POLICY_EVERY_MS || recorder == null) {
                lastCheck = now
                val next = WakePolicy.decide(signals(settings))
                if (next is WakePolicy.State.Stopped) { main.post { stopForPowerSave() }; break }
                if (next != state) {
                    val prev = state
                    state = next
                    if (prev is WakePolicy.State.Paused) resumeAt = now + WakePolicy.resumeDelayMs(prev.reason)
                    publish(next)
                }
            }
            val paused = state as? WakePolicy.State.Paused
            if (paused != null) {
                if (WakePolicy.releasesMic(paused.reason)) closeRecorder()
                SystemClock.sleep(PAUSED_POLL_MS)
                continue
            }
            if (SystemClock.elapsedRealtime() < resumeAt) { SystemClock.sleep(50); continue }
            val rec = recorder ?: openRecorder()?.also { det.reset(); stream.reset() }
            if (rec == null) { SystemClock.sleep(1_000); continue }
            if (!readFully(rec, chunk, gen)) { closeRecorder(); SystemClock.sleep(200); continue }

            val hit = stream.push(chunk)
            diag?.frame(chunk)
            if (hit && !enrolling) {
                Log.i(TAG, "wake detected (score=${"%.3f".format(stream.lastScore)})")
                closeRecorder()
                onDetected()
                // Do not listen again until Contralto has listened, run and spoken ([WakePolicy] SELF_BUSY/SPEAKING).
                SystemClock.sleep(DETECT_SETTLE_MS)
            }
        }
        closeRecorder()
    }

    /** Debug builds only: loudest level and best score per 2 s of sound (every 30 s in silence, best=-1). Never any audio. */
    private class WakeDiag(private val threshold: Float) {
        private var frames = 0
        private var quiet = 0
        private var level = Double.NEGATIVE_INFINITY
        private var best = -1f

        fun score(s: Float?) { if (s != null && s > best) best = s }

        fun frame(chunk: ShortArray) {
            level = maxOf(level, WakeGate.dbfs(chunk))
            if (++frames < 25) return
            if (best >= 0f || ++quiet % 15 == 0) Log.i(TAG, "wake diag level=%.0f dBFS best=%.4f need=%.3f".format(level, best, threshold))
            frames = 0; level = Double.NEGATIVE_INFINITY; best = -1f
        }
    }

    @SuppressLint("MissingPermission") // checked just before
    private fun openRecorder(): AudioRecord? {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) return null
        val min = AudioRecord.getMinBufferSize(WakePipeline.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, WakePipeline.SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakePipeline.CHUNK_SAMPLES * 2 * 4))
        }.getOrNull() ?: return null
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return null }
        runCatching { rec.startRecording() }.onFailure { rec.release(); return null }
        silenced = false
        recorder = rec
        return rec
    }

    private fun readFully(rec: AudioRecord, buf: ShortArray, gen: Int): Boolean {
        var off = 0
        while (off < buf.size && alive(gen)) {
            val n = rec.read(buf, off, buf.size - off)
            if (n <= 0) return false
            off += n
        }
        return off == buf.size
    }

    private fun closeRecorder() {
        val r = recorder ?: return
        recorder = null
        runCatching { r.stop() }
        r.release()
    }

    // ------------------------------------------------------------------ detection, notification

    private fun onDetected() {
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 60).apply { startTone(ToneGenerator.TONE_PROP_BEEP, 150) } }
            .onSuccess { tg -> main.postDelayed({ tg.release() }, 400) }
        runCatching {
            getSystemService(Vibrator::class.java)?.vibrate(VibrationEffect.createOneShot(40, VibrationEffect.DEFAULT_AMPLITUDE))
        }
        main.post {
            val svc = ContraltoAccessibilityService.instance
            if (svc == null || !svc.listenFromWake()) Log.i(TAG, "wake ignored (accessibility off or Contralto busy)")
        }
    }

    private fun publish(state: WakePolicy.State) {
        lastState = state
        val text = when (state) {
            WakePolicy.State.Listening -> uiString(R.string.wake_notif_listening, phraseText)
            is WakePolicy.State.Paused -> when (state.reason) {
                WakePolicy.Reason.CALL -> uiString(R.string.wake_notif_paused_call)
                WakePolicy.Reason.MIC_IN_USE -> uiString(R.string.wake_notif_paused_mic)
                WakePolicy.Reason.SCREEN_OFF -> uiString(R.string.wake_notif_paused_screen)
                WakePolicy.Reason.ENROLLING -> uiString(R.string.wake_notif_paused_enroll)
                WakePolicy.Reason.SELF_BUSY, WakePolicy.Reason.SELF_SPEAKING, WakePolicy.Reason.PROTECTED_APP ->
                    uiString(R.string.wake_notif_listening, phraseText) // short pauses: keep the text calm
            }
            is WakePolicy.State.Stopped -> uiString(R.string.wake_battery_saver_off)
        }
        main.post { notifyText(text) }
    }

    private fun notifyText(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val stop = PendingIntent.getService(this, 1, Intent(this, WakeService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_contralto).setColor(0xFFD2AE6A.toInt())
            .setContentTitle(uiString(R.string.wake_title, uiString(R.string.app_name)))
            .setContentText(text)
            .setOngoing(true)
            .setContentIntent(open)
            .addAction(Notification.Action.Builder(null, uiString(R.string.wake_notif_stop), stop).build())
            .setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private fun stopForPowerSave() {
        WakeSettings(this).enabled = false
        getSystemService(NotificationManager::class.java).notify(ASK_ID,
            Notification.Builder(this, CHANNEL).setSmallIcon(R.drawable.ic_stat_contralto).setColor(0xFFD2AE6A.toInt())
                .setContentTitle(uiString(R.string.wake_title, uiString(R.string.app_name)))
                .setContentText(uiString(R.string.wake_battery_saver_off)).setAutoCancel(true).build())
        stopSelf()
    }

    override fun onDestroy() {
        if (instance === this) instance = null
        running = false
        runCatching { audio.unregisterAudioRecordingCallback(recordingCallback) }
        worker.shutdown()
        runCatching { worker.awaitTermination(1, java.util.concurrent.TimeUnit.SECONDS) }
        closeRecorder()
        detector?.close(); detector = null
        super.onDestroy()
    }

    companion object {
        private const val TAG = "contralto.wake"
        private const val CHANNEL = "wake"
        private const val NOTIF_ID = 41
        private const val ASK_ID = 42
        private const val ACTION_STOP = "dev.contralto.app.wake.STOP"
        private const val ACTION_START = "dev.contralto.app.wake.START"
        private const val POLICY_EVERY_MS = 400L
        private const val PAUSED_POLL_MS = 250L
        private const val DETECT_SETTLE_MS = 1_500L

        /** Why the last start found no detector (Contralto's screen shows it); null when the detector loaded. */
        @Volatile var lastUnavailable: WakeUnavailable? = null
            private set

        /**
         * Starts the service. From Contralto's screen / the notification button this is allowed; from the accessibility
         * service in the background it may be refused, and then the "start listening?" notification is posted.
         */
        fun start(context: Context): Boolean = try {
            context.startForegroundService(Intent(context, WakeService::class.java).setAction(ACTION_START))
            true
        } catch (e: Exception) { // ForegroundServiceStartNotAllowedException
            Log.w(TAG, "start refused: ${e.javaClass.simpleName}")
            ensureChannel(context)
            postAskToStart(context)
            false
        }

        @Volatile private var instance: WakeService? = null

        /** The screen that records the owner's own phrase: meanwhile the service lets go of the microphone and cannot wake. */
        @Volatile private var enrollHolder: Any? = null
        private val enrolling: Boolean get() = enrollHolder != null

        @Synchronized fun holdForEnrollment(holder: Any) { enrollHolder = holder }

        /** Only the current holder can release, so a late onDestroy of an old screen cannot end a newer one's hold. */
        @Synchronized fun releaseEnrollment(holder: Any) { if (enrollHolder === holder) enrollHolder = null }

        /** The service is not recording (it needs up to about half a second after [holdForEnrollment]). */
        val micFree: Boolean get() = instance?.recorder == null

        /**
         * After the phrase or sensitivity changed on Contralto's screen: a running service switches detector in place
         * (no stop / start, so the microphone FGS is not re-requested); a stopped one is started if the switch is on.
         */
        fun reload(context: Context) {
            val svc = instance
            when {
                svc != null -> svc.main.post { svc.reloadNow() }
                WakeSettings(context).enabled -> start(context)
            }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, WakeService::class.java))
        }

        private fun ensureChannel(context: Context) {
            val nm = context.getSystemService(NotificationManager::class.java)
            if (nm.getNotificationChannel(CHANNEL) == null) {
                nm.createNotificationChannel(NotificationChannel(CHANNEL, context.uiString(R.string.wake_channel),
                    NotificationManager.IMPORTANCE_LOW))
            }
        }

        /** A notification whose button starts the service: a user action, which may start a microphone FGS. */
        private fun postAskToStart(context: Context) {
            val start = PendingIntent.getForegroundService(context, 2,
                Intent(context, WakeService::class.java).setAction(ACTION_START),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val app = context.uiString(R.string.app_name)
            context.getSystemService(NotificationManager::class.java).notify(ASK_ID,
                Notification.Builder(context, CHANNEL)
                    .setSmallIcon(R.drawable.ic_stat_contralto).setColor(0xFFD2AE6A.toInt())
                    .setContentTitle(context.uiString(R.string.wake_title, app))
                    .setContentText(context.uiString(R.string.wake_ask_start))
                    .setAutoCancel(true)
                    .addAction(Notification.Action.Builder(null, context.uiString(R.string.wake_ask_start_button), start).build())
                    .build())
        }
    }
}
