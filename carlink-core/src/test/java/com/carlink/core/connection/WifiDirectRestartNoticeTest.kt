package com.carlink.core.connection

import android.app.Application
import android.content.Context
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

    /** A marker as a connected Wi-Fi Direct session leaves it: zygote 575, 60 s after boot 12. */
    private fun markerUnderOldZygote() = prefs.edit().putInt("marker_zygote", 575)
        .putLong("marker_elapsed", 60_000L).putInt("marker_boot", 12).commit()

    /** CarLink back 40 s later under a new zygote, same boot: the system died under the session. */
    private fun startAfterSystemRestart() = WifiDirectCrashGuard.checkAfterStart(app, 2157, 100_000L, 12)

    @Test fun noNoticeWithoutARestart() {
        assertFalse(WifiDirectCrashGuard.noticePending(app))
        markerUnderOldZygote()
        WifiDirectCrashGuard.checkAfterStart(app, 575, 100_000L, 12) // same zygote: CarLink restarted, not the system
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun theFirstRestartRaisesItAndAnsweringClearsIt() {
        markerUnderOldZygote()
        startAfterSystemRestart()
        assertTrue("shown from the first restart, before Automatic blocks Wi-Fi Direct", WifiDirectCrashGuard.noticePending(app))
        assertFalse(WifiDirectCrashGuard.blocks(app))
        WifiDirectCrashGuard.dismissNotice(app)
        assertFalse(WifiDirectCrashGuard.noticePending(app))
    }

    @Test fun eachNewRestartRaisesItAgain() {
        markerUnderOldZygote()
        startAfterSystemRestart()
        WifiDirectCrashGuard.dismissNotice(app)
        markerUnderOldZygote()
        startAfterSystemRestart()
        assertTrue(WifiDirectCrashGuard.noticePending(app))
        assertTrue("two restarts in a day block it for Automatic", WifiDirectCrashGuard.blocks(app))
    }
}
