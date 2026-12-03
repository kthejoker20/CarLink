package com.carlink.core.connection.aa

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallModeGuardTest {
    private val call = "BluetoothHeadsetClientCall{mDevice: 1464044510, mId: 1, mUUID: 5e0cf322, mState: TERMINATED, " +
        "mNumber: 5550100, mMultiParty: false, mOutgoing: true, mInBandRing: false}"

    @Test fun readsTheHiddenCallClassesText() {
        assertEquals("1" to "TERMINATED", CallModeGuard.parseCall(call))
        assertEquals("2" to "ACTIVE", CallModeGuard.parseCall("{mId: 2, mState: ACTIVE}"))
        assertNull(CallModeGuard.parseCall("something else"))
    }

    /** Only after a call was seen to end, with none live and its audio closed for two seconds. */
    @Test fun stuckOnlyAfterACallEndedAndItsAudioClosed() {
        assertTrue(CallModeGuard.stuckAfterCall(callEnded = true, liveCall = false, audioClosedAt = 1_000, now = 3_000))
        assertFalse("too soon", CallModeGuard.stuckAfterCall(true, false, 1_000, 2_500))
        assertFalse("a call is live", CallModeGuard.stuckAfterCall(true, true, 1_000, 9_000))
        assertFalse("no call seen to end", CallModeGuard.stuckAfterCall(false, false, 1_000, 9_000))
        assertFalse("audio still open", CallModeGuard.stuckAfterCall(true, false, 0, 9_000))
    }

    @Test fun phoneNumbersNeverReachTheLog() {
        val masked = AudioForensics.maskNumbers(call)
        assertFalse(masked.contains("5550100"))
        assertTrue(masked.contains("mNumber: [masked], mMultiParty"))
    }
}
