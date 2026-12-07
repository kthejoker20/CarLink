package com.carlink.core.connection.aa

import android.app.Application
import android.media.AudioManager
import org.robolectric.RuntimeEnvironment
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class AaDirectionsVolumeTest {
    private val audio = RuntimeEnvironment.getApplication().getSystemService(AudioManager::class.java)

    @Test fun stepsUpToTheTarget() {
        shadowOf(audio).setStreamMaxVolume(40)
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 1, 0)
        assertEquals(AaDirectionsVolume.TARGET, AaDirectionsVolume.step(audio))
    }

    @Test fun stepsDownToTheTarget() {
        shadowOf(audio).setStreamMaxVolume(40)
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 38, 0)
        assertEquals(AaDirectionsVolume.TARGET, AaDirectionsVolume.step(audio))
    }

    @Test fun stopsAtASmallerMaximum() {
        shadowOf(audio).setStreamMaxVolume(7)
        audio.setStreamVolume(AudioManager.STREAM_VOICE_CALL, 2, 0)
        assertEquals(7, AaDirectionsVolume.step(audio))
    }
}
