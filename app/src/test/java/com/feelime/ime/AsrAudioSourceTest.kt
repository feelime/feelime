package com.feelime.ime

import android.media.MediaRecorder
import org.junit.Assert.assertEquals
import org.junit.Test

class AsrAudioSourceTest {

    @Test
    fun defaultsToMicWhenEchoCancellationDisabled() {
        assertEquals(MediaRecorder.AudioSource.MIC, resolveAsrAudioSource(false))
    }

    @Test
    fun usesVoiceCommunicationWhenEchoCancellationEnabled() {
        assertEquals(
            MediaRecorder.AudioSource.VOICE_COMMUNICATION,
            resolveAsrAudioSource(true),
        )
    }
}
