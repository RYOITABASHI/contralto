package dev.contralto.app.onboarding

import dev.contralto.app.BrainSettings
import dev.contralto.app.EndpointGuard
import dev.contralto.core.brain.LlamaServerCommand

/**
 * First-run setup (docs/first-run.md): one decision per screen, every screen can be skipped. Pure logic (no Android
 * types) so the order, the skipping rules and the launch decision are unit-tested; OnboardingActivity draws it.
 */
enum class Step { WELCOME, LANGUAGE, MIC, ACCESSIBILITY, NOTIFICATIONS, SHIZUKU, AI_SERVER, PROTECTED_APPS, LAUNCHER, DONE;
    companion object { fun parse(s: String?): Step? = entries.firstOrNull { it.name == s } }
}

/** What the device offers. [notificationsDeclared]: the app declares POST_NOTIFICATIONS (it posts none today). */
data class Device(val sdk: Int, val notificationsDeclared: Boolean)

object OnboardingFlow {
    /** The notification permission exists from Android 13 (API 33), and is only asked for if the app declares it. */
    fun applies(step: Step, d: Device): Boolean = when (step) {
        Step.NOTIFICATIONS -> d.sdk >= 33 && d.notificationsDeclared
        else -> true
    }

    fun steps(d: Device): List<Step> = Step.entries.filter { applies(it, d) }

    /** The screen after [step] (DONE stays DONE). */
    fun next(step: Step, d: Device): Step =
        Step.entries.drop(step.ordinal + 1).firstOrNull { applies(it, d) } ?: Step.DONE

    /** The screen before [step]; null on the first one. */
    fun back(step: Step, d: Device): Step? =
        Step.entries.take(step.ordinal).lastOrNull { applies(it, d) }

    /** 1-based position and count of the steps between WELCOME and DONE (for "3 / 8"); null on those two. */
    fun position(step: Step, d: Device): Pair<Int, Int>? {
        val middle = steps(d).filter { it != Step.WELCOME && it != Step.DONE }
        val i = middle.indexOf(step)
        return if (i < 0) null else (i + 1) to middle.size
    }

    /** Where a saved run resumes: the saved step if it still applies, else the next one that does. */
    fun resume(saved: Step?, d: Device): Step = when {
        saved == null -> Step.WELCOME
        applies(saved, d) -> saved
        else -> next(saved, d)
    }
}

/**
 * Whether the app opens the setup on launch. [completed]: finished or skipped before. [savedStep]: a run in progress.
 * [priorData]: settings or data from a version without the setup (the owner's phone): never shown automatically
 * there, the caller marks it completed ([Launch.SKIP_EXISTING]). It can always be run again from the settings screen.
 */
enum class Launch { SHOW, SKIP_EXISTING, NONE }

fun launchDecision(completed: Boolean, savedStep: Step?, priorData: Boolean): Launch = when {
    completed -> Launch.NONE
    savedStep != null -> Launch.SHOW
    priorData -> Launch.SKIP_EXISTING
    else -> Launch.SHOW
}

/** The AI server choice (docs/first-run.md 3). Cloud APIs are never offered; EndpointGuard refuses them. */
enum class BrainChoice { NONE, SERVER;
    companion object {
        /** The current setting: no endpoint saved = NONE. */
        fun of(endpoints: List<String>): BrainChoice = if (endpoints.isEmpty()) NONE else SERVER
    }
}

/**
 * What answers unknown screens: the server choice plus the managed on-device AI (BrainSettings.onDeviceEnabled,
 * OnDeviceBrainManager). No server + on-device = the on-device AI only; server + on-device = it is the fallback.
 */
enum class BrainMode { NONE, ON_DEVICE_ONLY, SERVER, SERVER_WITH_ON_DEVICE;
    companion object {
        fun of(choice: BrainChoice, onDevice: Boolean): BrainMode = when (choice) {
            BrainChoice.NONE -> if (onDevice) ON_DEVICE_ONLY else NONE
            BrainChoice.SERVER -> if (onDevice) SERVER_WITH_ON_DEVICE else SERVER
        }
    }
}

/** A file the managed on-device AI needs on the phone (the owner puts it there; nothing is downloaded). */
enum class OnDeviceFile { BINARY, MODEL }

sealed interface ServerCheck {
    data object Empty : ServerCheck
    /** [url] is not on this phone, the LAN or Tailscale (or not a URL). */
    data class Refused(val url: String) : ServerCheck
    data class Ok(val endpoints: List<String>) : ServerCheck
}

object BrainSetup {
    /** The "your AI server" field: every endpoint must pass [EndpointGuard]; the first refused one is reported. */
    fun checkServer(text: String): ServerCheck {
        val list = BrainSettings.parseEndpoints(text)
        if (list.isEmpty()) return ServerCheck.Empty
        list.firstOrNull { !EndpointGuard.isLocal(it.substringBefore('#')) }?.let { return ServerCheck.Refused(it) }
        return ServerCheck.Ok(list)
    }

    /** The paths the managed on-device AI still needs (empty = both are absolute paths LlamaServerCommand accepts). */
    fun onDeviceMissing(binary: String, model: String): Set<OnDeviceFile> = buildSet {
        if (!LlamaServerCommand.isPath(binary.trim())) add(OnDeviceFile.BINARY)
        if (!LlamaServerCommand.isPath(model.trim())) add(OnDeviceFile.MODEL)
    }

    /** The AI server's reading voice URL (TtsSettings.remoteUrl): one URL that passes [EndpointGuard]. */
    fun checkVoiceUrl(text: String): ServerCheck {
        val url = text.trim()
        if (url.isEmpty()) return ServerCheck.Empty
        if (!EndpointGuard.isLocal(url)) return ServerCheck.Refused(url)
        return ServerCheck.Ok(listOf(url))
    }

    /** The connection test's URL: the endpoint without its preset fragment, + "/models" (OpenAI-compatible). */
    fun modelsUrl(endpoint: String): String = endpoint.substringBefore('#').trimEnd('/') + "/models"

    /** Model ids from an OpenAI-compatible /models answer ({"data":[{"id":...}]}); empty when there are none. */
    fun parseModels(json: String): List<String> = runCatching {
        val root = kotlinx.serialization.json.Json.parseToJsonElement(json) as kotlinx.serialization.json.JsonObject
        val data = root["data"] as? kotlinx.serialization.json.JsonArray ?: return@runCatching emptyList()
        data.mapNotNull { e ->
            ((e as? kotlinx.serialization.json.JsonObject)?.get("id") as? kotlinx.serialization.json.JsonPrimitive)?.content
        }
    }.getOrDefault(emptyList())

    /**
     * Whether this phone can run a 4B model (docs/first-run.md 3 / on-device-brain.md: ~3.5-4 GB for 4B Q4; with
     * screenshots even a 12 GB phone hit the low-memory killer). By total RAM as Android reports it (a "12 GB" phone
     * reports about 11 GiB, an "8 GB" one about 7.3 GiB).
     */
    enum class OnDeviceFit { RECOMMENDED, NODES_ONLY, TOO_SMALL }

    fun onDeviceFit(totalMemBytes: Long): OnDeviceFit {
        val gib = totalMemBytes / (1024.0 * 1024 * 1024)
        return when {
            gib >= 10.0 -> OnDeviceFit.RECOMMENDED
            gib >= 6.5 -> OnDeviceFit.NODES_ONLY
            else -> OnDeviceFit.TOO_SMALL
        }
    }
}
