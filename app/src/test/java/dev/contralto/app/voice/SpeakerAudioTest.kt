package dev.contralto.app.voice

import android.media.AudioAttributes
import android.media.AudioManager
import kotlin.test.Test
import kotlin.test.assertEquals

class SpeakerAudioTest {
    @Test fun speechFollowsTheMediaVolumeAndOnlyDucksOthers() {
        assertEquals(AudioAttributes.USAGE_MEDIA, Speaker.TTS_USAGE) // media volume 0 = silent (owner's expectation)
        assertEquals(AudioAttributes.CONTENT_TYPE_SPEECH, Speaker.TTS_CONTENT)
        assertEquals(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK, Speaker.TTS_FOCUS)
    }
}
