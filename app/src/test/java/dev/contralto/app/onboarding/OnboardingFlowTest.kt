package dev.contralto.app.onboarding

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class OnboardingFlowTest {
    private val a12 = Device(sdk = 31, notificationsDeclared = true)
    private val a13 = Device(sdk = 33, notificationsDeclared = true)
    private val a13NoNotif = Device(sdk = 36, notificationsDeclared = false)

    @Test fun fullOrderOnAndroid13WithNotifications() {
        assertEquals(listOf(Step.WELCOME, Step.LANGUAGE, Step.MIC, Step.ACCESSIBILITY, Step.NOTIFICATIONS, Step.SHIZUKU,
            Step.AI_SERVER, Step.PROTECTED_APPS, Step.LAUNCHER, Step.DONE), OnboardingFlow.steps(a13))
    }

    @Test fun notificationStepOnlyFromAndroid13AndWhenDeclared() {
        assertTrue(Step.NOTIFICATIONS !in OnboardingFlow.steps(a12))
        assertTrue(Step.NOTIFICATIONS !in OnboardingFlow.steps(a13NoNotif))
        assertEquals(Step.SHIZUKU, OnboardingFlow.next(Step.ACCESSIBILITY, a12))
        assertEquals(Step.ACCESSIBILITY, OnboardingFlow.back(Step.SHIZUKU, a13NoNotif))
        assertEquals(Step.NOTIFICATIONS, OnboardingFlow.next(Step.ACCESSIBILITY, a13))
    }

    @Test fun walkingForwardVisitsEveryStepOnceAndEndsAtDone() {
        for (d in listOf(a12, a13, a13NoNotif)) {
            val seen = mutableListOf(Step.WELCOME)
            while (seen.last() != Step.DONE) seen += OnboardingFlow.next(seen.last(), d)
            assertEquals(OnboardingFlow.steps(d), seen)
            assertEquals(Step.DONE, OnboardingFlow.next(Step.DONE, d))
        }
    }

    @Test fun backIsTheInverseOfNext() {
        for (d in listOf(a12, a13)) {
            assertNull(OnboardingFlow.back(Step.WELCOME, d))
            for (s in OnboardingFlow.steps(d).drop(1)) assertEquals(s, OnboardingFlow.next(OnboardingFlow.back(s, d)!!, d))
        }
    }

    @Test fun positionCountsTheMiddleSteps() {
        assertNull(OnboardingFlow.position(Step.WELCOME, a13))
        assertNull(OnboardingFlow.position(Step.DONE, a13))
        assertEquals(1 to 8, OnboardingFlow.position(Step.LANGUAGE, a13))
        assertEquals(8 to 8, OnboardingFlow.position(Step.LAUNCHER, a13))
        assertEquals(7 to 7, OnboardingFlow.position(Step.LAUNCHER, a12))
    }

    @Test fun resumeSkipsAStepThatNoLongerApplies() {
        assertEquals(Step.WELCOME, OnboardingFlow.resume(null, a13))
        assertEquals(Step.AI_SERVER, OnboardingFlow.resume(Step.AI_SERVER, a13))
        assertEquals(Step.SHIZUKU, OnboardingFlow.resume(Step.NOTIFICATIONS, a12))
        assertEquals(Step.MIC, OnboardingFlow.resume(Step.parse("MIC"), a12))
        assertNull(Step.parse("NOPE"))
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

    @Test fun choiceFromSavedEndpoints() {
        assertEquals(BrainChoice.NONE, BrainChoice.of(emptyList()))
        assertEquals(BrainChoice.SERVER, BrainChoice.of(listOf("http://100.64.0.10:8091/v1")))
        assertEquals(BrainChoice.SERVER, BrainChoice.of(listOf("http://127.0.0.1:8080/v1#sico-gui-4b"))) // owner-run server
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
