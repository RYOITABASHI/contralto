package dev.contralto.core.wake.enroll

import dev.contralto.core.wake.WakeModelSpec
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * The owner's own wake phrase, in files/wake/custom/ (app-private): phrase.json (text, thresholds, head file name) and the
 * head. One phrase at most, and never any audio. A new one replaces the old one only once it is completely written.
 */
class CustomPhraseStore(wakeDir: File) {
    private val dir = File(wakeDir, DIR)
    private val info = File(dir, INFO)

    @Serializable
    private data class Info(val version: Int, val text: String, val head: String, val thresholds: WakeModelSpec.Thresholds)

    /** The stored phrase as a wake_models.json entry ([WakeModelSpec.withCustom]); null when there is none or it is damaged. */
    fun load(): WakeModelSpec.Phrase? = runCatching {
        val i = json.decodeFromString(Info.serializer(), info.readText())
        val t = i.thresholds
        require(i.version == 1 && WakeModelSpec.isSafeName(i.head) && PhraseAdvice.clean(i.text) == i.text)
        require(listOf(t.low, t.normal, t.high).all { it in 0f..1f } && t.low >= t.normal && t.normal >= t.high)
        val head = requireNotNull(LinearHead.parse(File(dir, i.head).readBytes()))
        WakeModelSpec.Phrase(ID, "", i.text, "$DIR/${i.head}", t, head.window, custom = true)
    }.getOrNull()

    fun save(text: String, result: EnrollResult) {
        val clean = requireNotNull(PhraseAdvice.clean(text)) { "bad phrase text" }
        dir.mkdirs()
        val bytes = result.head.toBytes()
        val name = "head_%08x.bin".format(bytes.contentHashCode())
        replace(File(dir, name), bytes)
        replace(info, json.encodeToString(Info.serializer(), Info(1, clean, name, result.thresholds)).toByteArray())
        dir.listFiles()?.forEach { if (it.name != name && it.name != INFO) it.delete() }
    }

    fun delete() { info.delete(); dir.deleteRecursively() }

    private fun replace(to: File, bytes: ByteArray) {
        val tmp = File(dir, to.name + ".tmp")
        tmp.writeBytes(bytes)
        Files.move(tmp.toPath(), to.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
    }

    companion object {
        const val ID = "custom"
        private const val DIR = "custom"
        private const val INFO = "phrase.json"
        private val json = Json { ignoreUnknownKeys = true }
    }
}
