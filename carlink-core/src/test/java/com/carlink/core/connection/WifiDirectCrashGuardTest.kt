package com.carlink.core.connection

import com.carlink.core.connection.WifiDirectCrashGuard.Marker
import com.carlink.core.connection.WifiDirectCrashGuard.RECENT_MILLIS
import com.carlink.core.connection.WifiDirectCrashGuard.STRIKE_WINDOW_MILLIS
import com.carlink.core.connection.WifiDirectCrashGuard.strikesAfter
import com.carlink.core.connection.WifiDirectCrashGuard.systemDied
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WifiDirectCrashGuardTest {
    // An attempt started 60 s after boot under zygote 575, in boot "a".
    private val marker = Marker(zygotePid = 575, elapsedMillis = 60_000, bootId = "a", bootWallMillis = 1_000_000)
    private fun now(zygote: Int, elapsed: Long, bootId: String? = "a", bootWall: Long = 1_000_000) = Marker(zygote, elapsed, bootId, bootWall)

    @Test fun aNewZygoteSoonAfterInTheSameBootIsTheSystemDying() {
        // The MT8163 unit: system_server died 14 to 45 s into the attempt, CarLink was back soon after.
        assertTrue(systemDied(marker, now(2157, 100_000)))
    }

    @Test fun theSameZygoteIsOnlyCarLinkRestarting() {
        // Swiped away, killed for memory, or reinstalled: zygote stayed.
        assertFalse(systemDied(marker, now(575, 100_000)))
    }

    @Test fun aRebootWithoutAClockDoesNotCount() {
        // A marker without the wall-clock time of its start (an older version's): a new boot id says nothing about how soon.
        assertFalse(systemDied(marker, now(400, 90_000, bootId = "b")))
        // Without a boot id, the time since boot going backwards still shows the reboot,
        assertFalse(systemDied(marker.copy(bootId = null), now(400, 30_000, bootId = null)))
        // and so does a boot that began at another wall-clock time.
        assertFalse(systemDied(marker.copy(bootId = null), now(400, 90_000, bootId = null, bootWall = 1_000_000 + 600_000)))
        assertTrue(systemDied(marker.copy(bootId = null), now(400, 90_000, bootId = null, bootWall = 1_000_000 + 2_000)))
    }

    @Test fun aLateRestartDoesNotCount() {
        // Whatever restarted the system long after the attempt began is not tied to Wi-Fi Direct's start.
        assertFalse(systemDied(marker, now(2157, marker.elapsedMillis + RECENT_MILLIS + 1)))
        assertTrue(systemDied(marker, now(2157, marker.elapsedMillis + RECENT_MILLIS)))
    }

    @Test fun unknownPidsNeverCount() {
        assertFalse(systemDied(marker, now(-1, 100_000)))
        assertFalse(systemDied(marker.copy(zygotePid = -1), now(2157, 100_000)))
    }

    @Test fun aMarkerThatDoesNotCountSaysWhy() {
        fun why(n: Marker) = WifiDirectCrashGuard.whyNotCounted(marker, n)
        assertEquals(null, why(now(2157, 100_000)))
        assertEquals("the system kept running (same zygote 575): only CarLink restarted", why(now(575, 100_000)))
        assertEquals("the stereo rebooted (a new boot id) and the clock does not say how soon", why(now(400, 90_000, bootId = "b")))
        assertEquals("the stereo rebooted (the time since boot went back) and the clock does not say how soon", why(now(400, 30_000)))
        assertEquals("the restart came 600 s after the Wi-Fi Direct attempt started (it counts within 180 s)", why(now(2157, 660_000)))
        assertEquals("the system's process id is unknown", why(now(-1, 100_000)))
    }

    // The attempt started at wall-clock 1_060_000 (60 s after the boot at 1_000_000).
    private val timed = marker.copy(wallMillis = 1_060_000)

    @Test fun aRebootSoonAfterTheAttemptStartedIsTheStereoGoingDownUnderIt() {
        // A kernel panic or the watchdog: a new boot id, and the new boot began 40 s after the attempt started.
        val back = now(400, 25_000, bootId = "b", bootWall = 1_100_000)
        assertEquals(WifiDirectCrashGuard.Restart.REBOOT, WifiDirectCrashGuard.judge(timed, back).restart)
        assertTrue(systemDied(timed, back))
        // The same without a readable boot id: the time since boot went back.
        assertEquals(WifiDirectCrashGuard.Restart.REBOOT,
            WifiDirectCrashGuard.judge(timed.copy(bootId = null), now(400, 25_000, bootId = null, bootWall = 1_100_000)).restart)
        // Up to RECENT_MILLIS counts.
        assertTrue(systemDied(timed, now(400, 25_000, bootId = "b", bootWall = 1_060_000 + RECENT_MILLIS)))
    }

    @Test fun aSystemRestartInTheSameBootIsToldFromAReboot() {
        assertEquals(WifiDirectCrashGuard.Restart.SYSTEM, WifiDirectCrashGuard.judge(timed, now(2157, 100_000)).restart)
    }

    @Test fun aParkedCarOrAnUnsetClockIsNotAReboot() {
        // The car was switched off during the session and on again an hour later.
        assertEquals("the stereo rebooted (a new boot id) 3600 s after the Wi-Fi Direct attempt started (it counts within 180 s): the car was switched off",
            WifiDirectCrashGuard.whyNotCounted(timed, now(400, 25_000, bootId = "b", bootWall = 1_060_000 + 3_600_000)))
        assertFalse(systemDied(timed, now(400, 25_000, bootId = "b", bootWall = 1_060_000 + RECENT_MILLIS + 1)))
        // The stereo came back with its clock at a default date before the attempt.
        assertEquals("the stereo rebooted (a new boot id) and its clock went back, so it does not say how soon",
            WifiDirectCrashGuard.whyNotCounted(timed, now(400, 25_000, bootId = "b", bootWall = 500_000)))
        // No clock at all at this start.
        assertFalse(systemDied(timed, now(400, 25_000, bootId = "b", bootWall = -1)))
    }

    @Test fun aSystemRestartBlocksAloneAndRebootsNeedTwo() {
        assertTrue(WifiDirectCrashGuard.blocksAfter(WifiDirectCrashGuard.Restart.SYSTEM, strikes = 1))
        assertFalse(WifiDirectCrashGuard.blocksAfter(WifiDirectCrashGuard.Restart.REBOOT, strikes = 1))
        assertTrue(WifiDirectCrashGuard.blocksAfter(WifiDirectCrashGuard.Restart.REBOOT, strikes = 2))
    }

    @Test fun aCountedRestartHoldsAutomaticOffForAWhile() {
        val struck = 5_000_000L
        assertFalse(WifiDirectCrashGuard.holding(null, struck))
        assertTrue(WifiDirectCrashGuard.holding(struck, struck + 1_000))
        assertTrue(WifiDirectCrashGuard.holding(struck, struck + WifiDirectCrashGuard.HOLD_MILLIS))
        assertFalse(WifiDirectCrashGuard.holding(struck, struck + WifiDirectCrashGuard.HOLD_MILLIS + 1))
        // A clock that went back (set late on this stereo) does not hold for ever.
        assertFalse(WifiDirectCrashGuard.holding(struck, struck - 1))
    }

    @Test fun homesDialogWaitsForTheBlockUnlessWifiDirectWasChosenByHand() {
        assertFalse(WifiDirectCrashGuard.raisesNotice(blocked = false, chosenByHand = false))
        assertTrue(WifiDirectCrashGuard.raisesNotice(blocked = true, chosenByHand = false))
        assertTrue(WifiDirectCrashGuard.raisesNotice(blocked = false, chosenByHand = true))
    }

    @Test fun strikesOutsideTheWindowAreDropped() {
        val now = 10 * STRIKE_WINDOW_MILLIS
        assertEquals(listOf(now), strikesAfter(listOf(now - STRIKE_WINDOW_MILLIS - 1), now))
        assertEquals(listOf(now - 1_000, now), strikesAfter(listOf(now - 1_000), now))
        // Only the newest STRIKES are kept.
        assertEquals(WifiDirectCrashGuard.STRIKES, strikesAfter(listOf(now - 3_000, now - 2_000, now - 1_000), now).size)
    }
}
