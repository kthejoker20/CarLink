package com.carlink.core.settings

import android.app.Application
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** "Directions audio stream" drives DiAuto's car volume groups: a stream turns them on, Automatic off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class DirectionsStreamTest {
    private val access = EngineAccess(RuntimeEnvironment.getApplication())
    private val choice = AdvancedSettings.all.first { it.id == "aa_directions_stream" }.control as Control.Choice

    @Test fun automaticByDefault() {
        assertEquals("-1", choice.read(access))
    }

    @Test fun aStreamTurnsOnCarVolumeGroupsWithTheAssistantAlongside() {
        choice.write(access, "5")
        assertTrue(access.aaBool("car-volume-groups", false))
        assertEquals(5, access.aaInt("car-navi-stream", -1))
        assertEquals(-1, access.aaInt("car-voice-stream", 0))
        assertEquals("5", choice.read(access))
    }

    @Test fun automaticTurnsThemOffAgain() {
        choice.write(access, "5")
        choice.write(access, "-1")
        assertFalse(access.aaBool("car-volume-groups", true))
        assertEquals("-1", choice.read(access))
    }

    @Test fun separateAudioStreamsIsOnByDefault() {
        val separate = AdvancedSettings.all.first { it.id == "aa_separate" }.control as Control.Toggle
        assertTrue(separate.read(access))
        assertTrue(com.andrerinas.openheadunit.utils.Settings(RuntimeEnvironment.getApplication()).separateAudioStreams)
    }

    @Test fun neverTheCallStream() {
        // Stream 0 is the call stream as a stream type, but to car volume groups it means "Android label only".
        assertFalse(choice.options.any { it.label.contains("call", ignoreCase = true) })
        assertTrue(choice.options.any { it.value == "5" && it.label == "Notification" })
    }
}
