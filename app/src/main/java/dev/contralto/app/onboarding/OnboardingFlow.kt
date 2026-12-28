package dev.contralto.app.onboarding

import dev.contralto.app.BrainSettings
import dev.contralto.app.EndpointGuard
import dev.contralto.core.brain.LlamaServerCommand

/**
 * First-run setup (docs/first-run.md): one decision per screen, every screen can be skipped. Pure logic (no Android
 * types) so the order, the skipping rules and the launch decision are unit-tested; OnboardingActivity draws it.
 * Shizuku and the protected apps are optional: the settings open them as single pages, the setup leaves them out.
 */
enum class Step { WELCOME, LANGUAGE, MIC, ACCESSIBILITY, SHIZUKU, AI_SERVER, PROTECTED_APPS, LAUNCHER, DONE;
    companion object { fun parse(s: String?): Step? = entries.firstOrNull { it.name == s } }
}

object OnboardingFlow {
    /** Opened from the settings only ([OnboardingActivity.EXTRA_PAGE]). */
    val PAGES = setOf(Step.SHIZUKU, Step.PROTECTED_APPS)

    val steps: List<Step> = Step.entries - PAGES

    /** The screen after [step] (DONE stays DONE). */
    fun next(step: Step): Step = steps.firstOrNull { it > step } ?: Step.DONE

    /** The screen before [step]; null on the first one. */
    fun back(step: Step): Step? = steps.lastOrNull { it < step }

    /** 1-based position and count of the steps between WELCOME and DONE (for "3 / 5"); null on those two and on pages. */
    fun position(step: Step): Pair<Int, Int>? {
        val middle = steps - setOf(Step.WELCOME, Step.DONE)
        val i = middle.indexOf(step)
        return if (i < 0) null else (i + 1) to middle.size
    }

    /** Where a saved run resumes: the saved step, or the next one when the setup no longer has it. */
    fun resume(saved: Step?): Step = when (saved) {
        null -> Step.WELCOME
        in PAGES -> next(saved)
        else -> saved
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

/** What answers unknown screens (docs/first-run.md 3). The only cloud service offered is the owner's own ChatGPT plan. */
enum class BrainChoice { CHATGPT, NONE, SERVER;
    companion object {
        /** The current setting: ChatGPT is asked first when it is on; no endpoint saved = NONE. */
        fun of(endpoints: List<String>, chatGpt: Boolean): BrainChoice =
            if (chatGpt) CHATGPT else if (endpoints.isEmpty()) NONE else SERVER
    }
}

/**
 * What answers unknown screens: the server choice plus the managed on-device AI (BrainSettings.onDeviceEnabled,
 * OnDeviceBrainManager). No server + on-device = the on-device AI only; server + on-device = it is the fallback.
 */
enum class BrainMode { CHATGPT, NONE, ON_DEVICE_ONLY, SERVER, SERVER_WITH_ON_DEVICE;
    companion object {
        fun of(choice: BrainChoice, onDevice: Boolean): BrainMode = when (choice) {
            BrainChoice.CHATGPT -> CHATGPT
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
