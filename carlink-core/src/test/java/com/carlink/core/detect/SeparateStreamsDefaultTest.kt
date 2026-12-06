package com.carlink.core.detect

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** "Separate audio streams" is on by default for car stereos, off on a handset whose earpiece would play directions. */
class SeparateStreamsDefaultTest {
    @Test fun onForAStereoEvenWhenItsAudioConfigListsAnEarpiece() {
        assertTrue(SeparateStreamsDefault.decide(handset = false, earpiece = true))
        assertTrue(SeparateStreamsDefault.decide(handset = false, earpiece = false))
    }

    @Test fun onForAHandsetWithoutAnEarpiece() {
        assertTrue(SeparateStreamsDefault.decide(handset = true, earpiece = false))
    }

    @Test fun offForAPhoneWithAnEarpiece() {
        assertFalse(SeparateStreamsDefault.decide(handset = true, earpiece = true))
    }
}
