package com.carlink.core.connection.aa

import android.app.Application
import android.media.AudioManager
import com.andrerinas.openheadunit.aap.protocol.Channel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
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

    @Test fun aKnobStepIsLoggedOnceNotOncePerStreamThatFollowsIt() {
        assertFalse("music itself", AudioForensics.mirroredVolume(stream = 3, alias = 3))
        assertTrue("TTS follows music", AudioForensics.mirroredVolume(stream = 9, alias = 3))
        assertFalse("no alias in the broadcast", AudioForensics.mirroredVolume(stream = 3, alias = -1))
    }

    @Test fun anAskLastsAnHourAcrossSessionsAndRestartsThenEndsItself() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("audio-log-test", 0)
        prefs.edit().clear().commit()
        val t0 = 1_000_000_000_000L
        assertFalse("not asked: nothing runs", AudioForensics.startIfAsked(app, prefs, t0))
        prefs.edit().putBoolean(AudioForensics.ENABLED_KEY, true).commit()
        assertTrue(AudioForensics.startIfAsked(app, prefs, t0))
        AudioForensics.stop()
        assertTrue("the next session, or the app after a restart, still records", AudioForensics.startIfAsked(app, prefs, t0 + 20 * 60_000))
        AudioForensics.stop()
        assertFalse("over after an hour", AudioForensics.startIfAsked(app, prefs, t0 + AudioForensics.LASTS_MILLIS + 1))
        assertFalse(prefs.getBoolean(AudioForensics.ENABLED_KEY, true))
        // Asked again later: a fresh hour.
        prefs.edit().putBoolean(AudioForensics.ENABLED_KEY, true).commit()
        assertTrue(AudioForensics.startIfAsked(app, prefs, t0 + 5 * AudioForensics.LASTS_MILLIS))
        AudioForensics.stop()
    }

    @Test fun switchingTheAskOffForgetsItsHourSoTheNextAskGetsAWholeOne() {
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("audio-log-off-test", 0)
        prefs.edit().clear().putBoolean(AudioForensics.ENABLED_KEY, true).commit()
        val t0 = 1_000_000_000_000L
        assertTrue(AudioForensics.startIfAsked(app, prefs, t0))
        prefs.edit().putBoolean(AudioForensics.ENABLED_KEY, false).commit()
        AudioForensics.switchedOff(prefs)
        // Two hours later, with no session start in between: the first ask's end is long past.
        prefs.edit().putBoolean(AudioForensics.ENABLED_KEY, true).commit()
        assertTrue(AudioForensics.startIfAsked(app, prefs, t0 + 2 * AudioForensics.LASTS_MILLIS))
        assertTrue(prefs.getBoolean(AudioForensics.ENABLED_KEY, false))
        assertTrue("a whole hour", AudioForensics.startIfAsked(app, prefs, t0 + 3 * AudioForensics.LASTS_MILLIS - 1))
        AudioForensics.stop()
    }

    @Test fun aStereoClockThatStartsBehindAfterARestartKeepsTheAsk() {
        // MT8163: the clock reads far in the past after boot; the ask must outlive the restart.
        val app = RuntimeEnvironment.getApplication()
        val prefs = app.getSharedPreferences("audio-log-clock-test", 0)
        prefs.edit().clear().putBoolean(AudioForensics.ENABLED_KEY, true).commit()
        val t0 = 1_000_000_000_000L
        assertTrue(AudioForensics.startIfAsked(app, prefs, t0))
        AudioForensics.stop()
        val behind = t0 - 300L * 24 * 60 * 60_000
        assertTrue("a fresh hour, not a cancelled ask", AudioForensics.startIfAsked(app, prefs, behind))
        assertTrue(prefs.getBoolean(AudioForensics.ENABLED_KEY, false))
        assertEquals(behind + AudioForensics.LASTS_MILLIS, prefs.getLong(AudioForensics.UNTIL_KEY, 0L))
        AudioForensics.stop()
    }

    @Test fun personalSettingsRowsAreLeftOut() {
        assertTrue(AudioForensics.personal("bt_last_call_number"))
        assertTrue(AudioForensics.personal("bt_phone_name"))
        assertTrue(AudioForensics.personal("bt_mac_addr"))
        assertFalse(AudioForensics.personal("volume_music"))
        assertFalse(AudioForensics.personal("bt_call_volume"))
    }

    @Test fun phoneNumbersNeverReachTheLog() {
        assertTrue(AudioForensics.carriesNumber("incoming_number"))
        assertTrue(AudioForensics.carriesNumber("android.bluetooth.headsetclient.extra.NUMBER"))
        assertFalse(AudioForensics.carriesNumber("state"))
    }

    @Test fun diagnosticsShowsAnHourThatEndedBetweenSessionsAsOff() {
        val t0 = 1_000_000_000_000L
        assertTrue("asked, no session yet", AudioForensics.recording(true, 0L, t0))
        assertTrue(AudioForensics.recording(true, t0 + 1, t0))
        assertFalse("the hour is over", AudioForensics.recording(true, t0 - 1, t0))
        assertFalse(AudioForensics.recording(false, 0L, t0))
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
