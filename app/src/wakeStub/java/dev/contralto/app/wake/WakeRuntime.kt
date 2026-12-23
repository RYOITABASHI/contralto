package dev.contralto.app.wake

import dev.contralto.core.wake.WakePipeline
import java.io.File

/**
 * Build without the wake-word runtime (default). onnxruntime-android is only added with
 * `./gradlew -Pcontralto.wakeword.ort=true ...` (arm64-v8a only, ~35 MB uncompressed): see docs/wakeword.md §5.
 */
object WakeRuntime {
    const val AVAILABLE = false
    fun open(mel: File, embedding: File, head: File, window: Int): WakeDetector = missing()
    fun open(mel: File, embedding: File, head: WakePipeline.HeadModel, window: Int): WakeDetector = missing()
    fun features(mel: File, embedding: File): WakeFeatures = missing()
    private fun missing(): Nothing =
        throw UnsupportedOperationException("wake-word runtime not built (-Pcontralto.wakeword.ort=true)")
}
