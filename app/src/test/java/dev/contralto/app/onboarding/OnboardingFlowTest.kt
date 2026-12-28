package dev.contralto.app.onboarding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnboardingFlowTest {
    @Test fun theSetupLeavesOutTheOptionalPages() {
        assertEquals(listOf(Step.WELCOME, Step.LANGUAGE, Step.MIC, Step.ACCESSIBILITY, Step.AI_SERVER, Step.LAUNCHER, Step.DONE),
            OnboardingFlow.steps)
    }

    @Test fun walkingForwardVisitsEveryStepOnceAndEndsAtDone() {
        val seen = mutableListOf(Step.WELCOME)
        while (seen.last() != Step.DONE) seen += OnboardingFlow.next(seen.last())
        assertEquals(OnboardingFlow.steps, seen)
        assertEquals(Step.DONE, OnboardingFlow.next(Step.DONE))
    }

    @Test fun backIsTheInverseOfNext() {
        assertNull(OnboardingFlow.back(Step.WELCOME))
        for (s in OnboardingFlow.steps.drop(1)) assertEquals(s, OnboardingFlow.next(OnboardingFlow.back(s)!!))
    }

    @Test fun positionCountsTheMiddleSteps() {
        for (s in OnboardingFlow.PAGES + Step.WELCOME + Step.DONE) assertNull(OnboardingFlow.position(s))
        assertEquals(1 to 5, OnboardingFlow.position(Step.LANGUAGE))
        assertEquals(5 to 5, OnboardingFlow.position(Step.LAUNCHER))
    }

    @Test fun resumeSkipsAStepThatTheSetupNoLongerHas() {
        assertEquals(Step.WELCOME, OnboardingFlow.resume(null))
        assertEquals(Step.AI_SERVER, OnboardingFlow.resume(Step.AI_SERVER))
        // Saved by 0.1.x, updated in the middle of the setup.
        assertEquals(Step.AI_SERVER, OnboardingFlow.resume(Step.parse("SHIZUKU")))
        assertEquals(Step.LAUNCHER, OnboardingFlow.resume(Step.parse("PROTECTED_APPS")))
        assertEquals(Step.WELCOME, OnboardingFlow.resume(Step.parse("NOTIFICATIONS")))
    }

    @Test fun launchDecision() {
        // Fresh install: show. The owner's phone (data from before the setup existed): skip and mark done.
        assertEquals(Launch.SHOW, launchDecision(completed = false, savedStep = null, priorData = false))
        assertEquals(Launch.SKIP_EXISTING, launchDecision(completed = false, savedStep = null, priorData = true))
        // Once finished or skipped: never again automatically.
        assertEquals(Launch.NONE, launchDecision(completed = true, savedStep = null, priorData = false))
        assertEquals(Launch.NONE, launchDecision(completed = true, savedStep = Step.MIC, priorData = true))
        // A run in progress resumes even though it already wrote settings (which look like prior data).
        assertEquals(Launch.SHOW, launchDecision(completed = false, savedStep = Step.AI_SERVER, priorData = true))
    }

    @Test fun serverFieldIsCheckedByEndpointGuard() {
        assertEquals(ServerCheck.Empty, BrainSetup.checkServer("  "))
        assertEquals(ServerCheck.Ok(listOf("http://192.168.1.10:8091/v1", "http://127.0.0.1:8080/v1#sico-gui-4b")),
            BrainSetup.checkServer("http://192.168.1.10:8091/v1, http://127.0.0.1:8080/v1#sico-gui-4b"))
        assertEquals(ServerCheck.Refused("https://api.openai.com/v1"),
            BrainSetup.checkServer("http://192.168.1.10:8091/v1 https://api.openai.com/v1"))
        assertEquals(ServerCheck.Refused("server.local"), BrainSetup.checkServer("server.local"))
    }

    @Test fun choiceFromTheSettings() {
        assertEquals(BrainChoice.NONE, BrainChoice.of(emptyList(), chatGpt = false))
        assertEquals(BrainChoice.SERVER, BrainChoice.of(listOf("http://100.64.0.10:8091/v1"), chatGpt = false))
        assertEquals(BrainChoice.SERVER, BrainChoice.of(listOf("http://127.0.0.1:8080/v1#sico-gui-4b"), chatGpt = false)) // owner-run server
        assertEquals(BrainChoice.CHATGPT, BrainChoice.of(emptyList(), chatGpt = true))
        assertEquals(BrainChoice.CHATGPT, BrainChoice.of(listOf("http://100.64.0.10:8091/v1"), chatGpt = true)) // asked first
        assertEquals(BrainMode.CHATGPT, BrainMode.of(BrainChoice.CHATGPT, onDevice = true))
    }

    @Test fun noServerPlusOnDeviceIsTheOnDeviceOnlyMode() {
        assertEquals(BrainMode.NONE, BrainMode.of(BrainChoice.NONE, onDevice = false))
        assertEquals(BrainMode.ON_DEVICE_ONLY, BrainMode.of(BrainChoice.NONE, onDevice = true))
        assertEquals(BrainMode.SERVER, BrainMode.of(BrainChoice.SERVER, onDevice = false))
        assertEquals(BrainMode.SERVER_WITH_ON_DEVICE, BrainMode.of(BrainChoice.SERVER, onDevice = true))
        // What the brain is built from (Components.brain): no configured endpoint + the managed one = on-device only.
        val managed = dev.contralto.app.BrainSettings.managedEndpointUrl(dev.contralto.core.brain.LlamaServerCommand.DEFAULT_PORT, "sico-gui-4b")
        assertEquals(listOf("http://127.0.0.1:18095/v1#sico-gui-4b"), dev.contralto.core.brain.FallbackOrder.endpoints(emptyList(), managed))
    }

    @Test fun onDeviceNeedsBothPaths() {
        assertEquals(setOf(OnDeviceFile.BINARY, OnDeviceFile.MODEL), BrainSetup.onDeviceMissing("", ""))
        assertEquals(setOf(OnDeviceFile.MODEL), BrainSetup.onDeviceMissing("/data/local/tmp/llama/bin/llama-server", "model.gguf"))
        assertEquals(emptySet(), BrainSetup.onDeviceMissing(" /data/local/tmp/llama/bin/llama-server ", "/sdcard/m/sico.gguf"))
    }

    @Test fun readingVoiceUrlIsCheckedByEndpointGuard() {
        assertEquals(ServerCheck.Empty, BrainSetup.checkVoiceUrl(" "))
        assertEquals(ServerCheck.Ok(listOf("http://100.64.0.10:8092")), BrainSetup.checkVoiceUrl("http://100.64.0.10:8092"))
        assertEquals(ServerCheck.Refused("https://tts.example.com"), BrainSetup.checkVoiceUrl("https://tts.example.com"))
    }

    @Test fun connectionTestUrlAndModels() {
        assertEquals("http://127.0.0.1:8080/v1/models", BrainSetup.modelsUrl("http://127.0.0.1:8080/v1#sico-gui-4b"))
        assertEquals("http://10.0.0.2:8091/v1/models", BrainSetup.modelsUrl("http://10.0.0.2:8091/v1/"))
        assertEquals(listOf("qwen3vl", "sico"),
            BrainSetup.parseModels("""{"object":"list","data":[{"id":"qwen3vl","object":"model"},{"id":"sico"}]}"""))
        assertEquals(emptyList(), BrainSetup.parseModels("""{"data":[]}"""))
        assertEquals(emptyList(), BrainSetup.parseModels("<html>"))
    }

    @Test fun onDeviceFitByTotalRam() {
        val gib = 1024L * 1024 * 1024
        assertEquals(BrainSetup.OnDeviceFit.RECOMMENDED, BrainSetup.onDeviceFit(11 * gib))      // "12 GB" phone
        assertEquals(BrainSetup.OnDeviceFit.NODES_ONLY, BrainSetup.onDeviceFit(73 * gib / 10))  // "8 GB" phone
        assertEquals(BrainSetup.OnDeviceFit.TOO_SMALL, BrainSetup.onDeviceFit(55 * gib / 10))   // "6 GB" phone
    }
}
