package dev.contralto.app.wake

import dev.contralto.app.R
import dev.contralto.core.wake.WakeModelSpec
import dev.contralto.core.wake.enroll.CustomPhraseStore
import dev.contralto.core.wake.enroll.EnrollResult
import dev.contralto.core.wake.enroll.LinearHead
import java.io.File
import java.nio.file.Files
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class EnrollmentTest {
    private val dir = Files.createTempDirectory("wake").toFile()
    private val store = CustomPhraseStore(dir)
    private val settings = WakeSettings(MemoryPrefs())
    private val result = EnrollResult(LinearHead(FloatArray(1536) { 0.1f }, -1f), WakeModelSpec.Thresholds(0.9f, 0.8f, 0.7f))

    @AfterTest fun clean() { dir.deleteRecursively() }

    @Test fun registeringAloneDoesNotSwitch() {
        assertFalse(Enrollment.save(store, settings, "ねえミナ", result, select = false))
        assertNull(settings.phraseId) // the shipped phrase stays
        assertEquals("ねえミナ", store.load()!!.text)
        assertTrue(Enrollment.save(store, settings, "ねえハル", result, select = true))
        assertEquals(CustomPhraseStore.ID, settings.phraseId)
        // recorded again while chosen: still chosen, and the service must reload
        assertTrue(Enrollment.save(store, settings, "ねえハル", result, select = false))
    }

    @Test fun deletingTheChosenPhraseFallsBackToAutomatic() {
        Enrollment.save(store, settings, "ねえミナ", result, select = true)
        assertTrue(Enrollment.delete(store, settings))
        assertNull(settings.phraseId); assertNull(store.load())
        Enrollment.save(store, settings, "ねえミナ", result, select = false)
        settings.phraseId = "en_contralto"
        assertFalse(Enrollment.delete(store, settings))
        assertEquals("en_contralto", settings.phraseId)
    }

    @Test fun missingOrBrokenDataIsExplained() {
        val bank = File(dir, "bank"); val noise = File(dir, "noise")
        assertEquals(R.string.enroll_no_data, Enrollment.dataProblem(bank, noise))
        bank.writeText("CWNB"); noise.writeText("CWNS")
        assertEquals(R.string.enroll_bad_data, assertNotNull(Enrollment.dataProblem(bank, noise)))
    }

    /** The recordings live in EnrollSession's memory: no code of the feature writes files except the phrase store. */
    @Test fun noCodePathWritesOrSendsAudio() {
        val sources = listOf("EnrollActivity.kt", "Enrollment.kt").map { File("src/main/java/dev/contralto/app/wake/$it") } +
            File("../core/src/main/kotlin/dev/contralto/core/wake/enroll").listFiles()!!.filter { it.name != "CustomPhrase.kt" }
        val banned = Regex("""writeBytes|writeText|outputStream|OutputStream|RandomAccessFile|MediaMuxer|okhttp|Socket|HttpURL""")
        for (f in sources) assertFalse(banned.containsMatchIn(f.readText()), f.name)
        val activity = sources[0].readText()
        for (way in listOf("onStop", "onDestroy"))
            assertTrue(Regex("override fun $way\\(\\) \\{\\s+leave\\(\\)").containsMatchIn(activity), way)
        assertTrue(Regex("""private fun leave\(\) \{\s+micRun\+\+\s+session\.close\(\)\s+WakeService\.releaseEnrollment\(this\)""").containsMatchIn(activity))
    }
}
