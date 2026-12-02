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
    // Connected 60 s after boot under zygote 575, boot 12.
    private val marker = Marker(zygotePid = 575, elapsedMillis = 60_000, bootCount = 12)

    @Test fun aNewZygoteSoonAfterWithoutARebootIsTheSystemDying() {
        // The MT8163 unit: system_server died ~20 s in, CarLink was back ~40 s after connecting.
        assertTrue(systemDied(marker, zygotePidNow = 2157, elapsedNow = 100_000, bootCountNow = 12))
    }

    @Test fun theSameZygoteIsOnlyCarLinkRestarting() {
        // Swiped away, killed for memory, or reinstalled: zygote stayed.
        assertFalse(systemDied(marker, zygotePidNow = 575, elapsedNow = 100_000, bootCountNow = 12))
    }

    @Test fun aRealRebootDoesNotCount() {
        // The car switched off and on: a new boot count, even when the new boot is already past the marker's time.
        assertFalse(systemDied(marker, zygotePidNow = 400, elapsedNow = 90_000, bootCountNow = 13))
        // Without a boot count, the time since boot going backwards still shows the reboot.
        assertFalse(systemDied(marker.copy(bootCount = -1), zygotePidNow = 400, elapsedNow = 30_000, bootCountNow = -1))
    }

    @Test fun aLateRestartDoesNotCount() {
        // A session that ran for a while: whatever restarted the system later is not tied to Wi-Fi Direct's start.
        assertFalse(systemDied(marker, zygotePidNow = 2157, elapsedNow = marker.elapsedMillis + RECENT_MILLIS + 1, bootCountNow = 12))
        assertTrue(systemDied(marker, zygotePidNow = 2157, elapsedNow = marker.elapsedMillis + RECENT_MILLIS, bootCountNow = 12))
    }

    @Test fun unknownPidsNeverCount() {
        assertFalse(systemDied(marker, zygotePidNow = -1, elapsedNow = 100_000, bootCountNow = 12))
        assertFalse(systemDied(marker.copy(zygotePid = -1), zygotePidNow = 2157, elapsedNow = 100_000, bootCountNow = 12))
    }

    @Test fun strikesOutsideTheWindowAreDropped() {
        val now = 10 * STRIKE_WINDOW_MILLIS
        assertEquals(listOf(now), strikesAfter(listOf(now - STRIKE_WINDOW_MILLIS - 1), now))
        assertEquals(listOf(now - 1_000, now), strikesAfter(listOf(now - 1_000), now))
        // Only the newest STRIKES are kept.
        assertEquals(WifiDirectCrashGuard.STRIKES, strikesAfter(listOf(now - 3_000, now - 2_000, now - 1_000), now).size)
    }
}
