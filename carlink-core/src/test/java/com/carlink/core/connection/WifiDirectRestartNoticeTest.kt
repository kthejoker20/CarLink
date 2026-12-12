package com.carlink.core.connection

import android.app.Application
import android.content.Context
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** Home's "Wi-Fi Direct restarted this stereo" dialog: raised by a restart under Wi-Fi Direct, gone once answered. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class)
class WifiDirectRestartNoticeTest {
    private val app: Application get() = RuntimeEnvironment.getApplication()
    private val prefs get() = app.getSharedPreferences("carlink_wifi_direct_crash", Context.MODE_PRIVATE)

    /** A marker as a Wi-Fi Direct attempt leaves it: zygote 575, 60 s after boot, boot "a". */
    private fun markerUnderOldZygote() = prefs.edit().putInt("marker_zygote", 575)
        .putLong("marker_elapsed", 60_000L).putString("marker_boot_id", "a").putLong("marker_boot_wall", 1_000_000L).commit()

    private fun now(zygote: Int, elapsed: Long = 100_000L, bootId: String = "a") = WifiDirectCrashGuard.Marker(zygote, elapsed, bootId, 1_000_000L)

    /** CarLink back 40 s later under a new zygote, same boot: the system died under the attempt. */
    private fun startAfterSystemRestart() = WifiDirectCrashGuard.checkAfterStart(app, now(2157))

    @Test fun noNoticeWithoutARestart() {
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(575)) // same zygote: CarLink restarted, not the system
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    /** A marker with the wall-clock time of its start, and CarLink back in a new boot that began [bootAfterMillis] after it. */
    private fun startAfterReboot(bootAfterMillis: Long = 40_000L, pause: () -> Unit = {}) {
        markerUnderOldZygote()
        prefs.edit().putLong("marker_wall", 1_060_000L).commit()
        WifiDirectCrashGuard.checkAfterStart(app, WifiDirectCrashGuard.Marker(400, 25_000L, "b", 1_060_000L + bootAfterMillis), pauseAutomaticStarts = pause)
    }

    @Test fun theFirstSystemRestartBlocksWifiDirectAndRaisesItUntilAnswered() {
        markerUnderOldZygote()
        startAfterSystemRestart()
        assertTrue("the system restarting under the attempt is this failure's own mark: no second restart", WifiDirectCrashGuard.blocks(app))
        assertTrue(WifiDirectCrashGuard.skips(app))
        assertTrue(WifiDirectCrashGuard.noticePending(app))
        assertTrue("Diagnostics says since when", WifiDirectCrashGuard.blockedSince(app)!! > 0L)
        WifiDirectCrashGuard.dismissNotice(app)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun oneRebootHoldsAutomaticOffWithoutBlockingOrADialog() {
        startAfterReboot()
        assertFalse("a reboot can be the engine being cranked: one does not block", WifiDirectCrashGuard.blocks(app))
        assertTrue("but Automatic does not walk into the same reboot at once", WifiDirectCrashGuard.holdsOff(app))
        assertTrue(WifiDirectCrashGuard.skips(app))
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        assertEquals(null, WifiDirectCrashGuard.blockedSince(app))
    }

    @Test fun theSecondRebootInADayBlocks() {
        startAfterReboot()
        var paused = 0
        startAfterReboot { paused++ }
        assertTrue(WifiDirectCrashGuard.blocks(app))
        assertTrue(WifiDirectCrashGuard.noticePending(app))
        assertEquals(1, paused)
    }

    @Test fun aCarSwitchedOffAndOnLaterIsNotCounted() {
        startAfterReboot(bootAfterMillis = 3_600_000L)
        assertFalse(WifiDirectCrashGuard.skips(app))
        assertFalse(prefs.contains("strikes"))
        assertFalse("the marker is used up", prefs.contains("marker_elapsed"))
    }

    @Test fun aLongSessionLiftsTheHold() {
        startAfterReboot()
        // The driver's own Wi-Fi Direct session stays up past PROVEN_MILLIS.
        prefs.edit().putLong("marker_elapsed", 1L)
            .putLong("marker_connected_elapsed", android.os.SystemClock.elapsedRealtime() - WifiDirectCrashGuard.PROVEN_MILLIS).commit()
        WifiDirectCrashGuard.ended(app)
        assertFalse(WifiDirectCrashGuard.skips(app))
    }

    @Test fun aDriverWhoChoseWifiDirectIsToldAtTheFirstRestartAndAtEachNewOne() {
        markerUnderOldZygote()
        var paused = 0
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true) { paused++ }
        assertTrue("nothing else stops the loop for a manual choice", WifiDirectCrashGuard.noticePending(app))
        assertEquals("automatic starts wait, or the next attempt restarts the stereo before the dialog is read", 1, paused)
        assertTrue("a system restart also blocks it for Automatic, whatever the driver chose", WifiDirectCrashGuard.blocks(app))
        WifiDirectCrashGuard.dismissNotice(app)
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true)
        assertTrue(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun tryAgainLiftsTheBlockAndStartsTheCountAfresh() {
        startAfterReboot()
        startAfterReboot()
        WifiDirectCrashGuard.tryAgain(app)
        assertFalse(WifiDirectCrashGuard.blocks(app))
        assertFalse("the hold goes with the count", WifiDirectCrashGuard.skips(app))
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        assertEquals(null, WifiDirectCrashGuard.blockedSince(app))
        startAfterReboot()
        assertFalse("one new reboot is one strike again", WifiDirectCrashGuard.blocks(app))
    }

    @Test fun aMarkerThatDoesNotCountIsLoggedWithTheReason() {
        com.carlink.core.diagnostics.EventLog.clear()
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(400, 20_000L, bootId = "b")) // the car was switched off and on
        val line = com.carlink.core.diagnostics.EventLog.entries.value.joinToString("\n") { it.toString() }
        assertTrue(line, line.contains("not counted as a system restart: the stereo rebooted (a new boot id)"))
    }

    /** The MT8163 unit mostly died while the phone was still joining: the attempt's start leaves the marker. */
    @Test fun anAttemptThatNeverConnectedStillCounts() {
        WifiDirectCrashGuard.started(app) // no connected() after it: the system dies while the phone joins
        assertTrue("the start leaves the marker", prefs.contains("marker_elapsed"))
        prefs.edit().putInt("marker_zygote", 575).commit() // the test JVM has no zygote
        val left = WifiDirectCrashGuard.Marker(575, prefs.getLong("marker_elapsed", -1),
            prefs.getString("marker_boot_id", null), prefs.getLong("marker_boot_wall", -1))
        WifiDirectCrashGuard.checkAfterStart(app, left.copy(zygotePid = 2157, elapsedMillis = left.elapsedMillis + 20_000), chosenByHand = true)
        assertTrue(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun anAttemptThatEndedInThisProcessLeavesNothing() {
        WifiDirectCrashGuard.started(app)
        WifiDirectCrashGuard.ended(app)
        assertFalse(prefs.contains("marker_elapsed"))
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    /** Wi-Fi Direct failed and the next path (hotspot, USB) started without the session going idle. */
    @Test fun theNextPathEndsTheWifiDirectAttempt() {
        WifiDirectCrashGuard.starting(app, com.carlink.core.settings.WirelessPath.WIFI_DIRECT)
        assertTrue(prefs.contains("marker_elapsed"))
        WifiDirectCrashGuard.starting(app, com.carlink.core.settings.WirelessPath.CAR_HOTSPOT)
        assertFalse("a restart during the hotspot attempt is not Wi-Fi Direct's", prefs.contains("marker_elapsed"))
        WifiDirectCrashGuard.checkAfterStart(app, now(2157), chosenByHand = true)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        assertFalse(prefs.contains("strikes"))
        WifiDirectCrashGuard.starting(app, com.carlink.core.settings.WirelessPath.WIFI_DIRECT)
        WifiDirectCrashGuard.starting(app, null) // USB
        assertFalse(prefs.contains("marker_elapsed"))
    }

    @Test fun automaticStartsArePausedOnlyWhenTheDialogIsRaised() {
        var paused = 0
        startAfterReboot { paused++ } // Automatic, one reboot: held, toast only
        assertEquals(0, paused)
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, now(2157)) { paused++ } // the system restarted: blocked, dialog
        assertEquals(1, paused)
    }
}
