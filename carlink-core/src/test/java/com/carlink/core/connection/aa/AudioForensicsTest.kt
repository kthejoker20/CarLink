package com.carlink.core.connection.aa

import android.app.Application
import android.media.AudioManager
import com.andrerinas.openheadunit.aap.protocol.Channel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class AudioForensicsTest {
    @Test fun modesAreNamed() {
        assertEquals("NORMAL", AudioForensics.modeName(AudioManager.MODE_NORMAL))
        assertEquals("IN_CALL", AudioForensics.modeName(AudioManager.MODE_IN_CALL))
        assertEquals("IN_COMMUNICATION", AudioForensics.modeName(AudioManager.MODE_IN_COMMUNICATION))
        assertEquals("MODE_7", AudioForensics.modeName(7))
    }

    /** A whole session's calls never throw: read-only, every system read guarded. */
    @Test fun aSessionRunsWithoutThrowing() {
        AudioForensics.start(RuntimeEnvironment.getApplication())
        val pcm = byteArrayOf(0, 0, 0x10, 0x20, 0xff.toByte(), 0x7f)
        AudioForensics.onPcm(Channel.ID_AU1, pcm, pcm.size)
        AudioForensics.onPcm(Channel.ID_AUD, pcm, pcm.size)
        AudioForensics.stop()
        Thread.sleep(300)
    }
}
