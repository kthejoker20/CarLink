package com.carlink.app.switcher

import com.carlink.app.switcher.MediaSource.PHONE
import com.carlink.app.switcher.MediaSource.RADIO
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Fork: the radio bar shows whatever started playing last, the radio or the phone (Spotify, iHeartRadio). */
class MediaSourcePickerTest {
    @Test fun nothingKnownShowsNothing() = assertNull(MediaSourcePicker().active)

    @Test fun thePhoneStartingTakesTheBarFromThePlayingRadio() {
        val p = MediaSourcePicker()
        assertEquals(RADIO, p.onRadio(playing = true, frequencyKhz = 96_100))
        assertEquals(PHONE, p.onPhone(playing = true))
    }

    @Test fun theRadioRepeatingPlayingWithANewSongDoesNotTakeTheBarBack() {
        val p = MediaSourcePicker()
        p.onRadio(true, 96_100)
        p.onPhone(true)
        assertEquals(PHONE, p.onRadio(true, 96_100))
        assertEquals(PHONE, p.onRadio(true, 0))
    }

    @Test fun tuningTheRadioOrPressingPlayTakesTheBarBack() {
        val p = MediaSourcePicker()
        p.onRadio(true, 96_100)
        p.onPhone(true)
        assertEquals(RADIO, p.onRadio(true, 102_900))
        p.onPhone(false); p.onPhone(true)
        assertEquals(PHONE, p.active)
        p.onRadio(false, 102_900)
        assertEquals(RADIO, p.onRadio(true, 102_900))
    }

    @Test fun pausingThePhoneGoesBackToTheRadioStillPlaying() {
        val p = MediaSourcePicker()
        p.onRadio(true, 96_100)
        p.onPhone(true)
        assertEquals(RADIO, p.onPhone(false))
    }

    @Test fun pausingThePhoneWithTheRadioStoppedKeepsThePhone() {
        val p = MediaSourcePicker()
        p.onRadio(false, 96_100)
        p.onPhone(true)
        assertEquals(PHONE, p.onPhone(false))
    }

    @Test fun stoppingTheRadioGoesToThePhoneStillPlaying() {
        val p = MediaSourcePicker()
        p.onPhone(true)
        p.onRadio(false, 96_100); p.onRadio(true, 96_100)
        assertEquals(RADIO, p.active)
        assertEquals(PHONE, p.onRadio(false, 96_100))
    }

    @Test fun theSessionEndingGoesBackToTheRadio() {
        val p = MediaSourcePicker()
        p.onRadio(true, 96_100)
        p.onPhone(true)
        assertEquals(RADIO, p.onPhoneGone())
        val phoneOnly = MediaSourcePicker()
        phoneOnly.onPhone(true)
        assertNull(phoneOnly.onPhoneGone())
    }

    @Test fun theRestoredStationShowsUntilSomethingPlays() {
        val p = MediaSourcePicker()
        assertEquals(RADIO, p.onRadio(true, 96_100, restored = true))
        assertEquals(PHONE, p.onPhone(true))
        // OpenRadioFM's first real report after the restore is a start.
        val q = MediaSourcePicker()
        q.onRadio(true, 96_100, restored = true)
        assertEquals(RADIO, q.onRadio(true, 96_100))
    }

    @Test fun thePhonePausedAtConnectShowsOnlyWhenThereIsNoRadio() {
        val p = MediaSourcePicker()
        p.onRadio(true, 96_100)
        assertEquals(RADIO, p.onPhone(false))
        assertEquals(PHONE, MediaSourcePicker().onPhone(false))
    }
}
