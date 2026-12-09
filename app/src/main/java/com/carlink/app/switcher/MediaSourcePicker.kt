package com.carlink.app.switcher

/** Fork: where the floating button's song comes from. */
enum class MediaSource { RADIO, PHONE }

/**
 * Fork: which source the radio bar and panel show (the driver asked for "whatever is playing").
 *
 * The one that started playing last wins. A start is a source going from stopped to playing, or the
 * radio tuning to another frequency while it plays: OpenRadioFM repeats "playing" with every song
 * change, even (perhaps) while the phone's sound has the speakers, so a repeat is not a start.
 * When the shown source stops and the other one still plays, the other one is shown. With nothing
 * playing, the last one stays.
 */
class MediaSourcePicker {
    var active: MediaSource? = null
        private set

    private var radioKnown = false
    private var radioPlaying = false
    private var radioKhz = 0
    private var phoneKnown = false
    private var phonePlaying = false

    /** OpenRadioFM's latest report ([restored]: the last station brought back at start, before any report). */
    fun onRadio(playing: Boolean, frequencyKhz: Int, restored: Boolean = false): MediaSource? {
        if (restored) {
            radioKnown = true
            if (frequencyKhz != 0) radioKhz = frequencyKhz
            if (active == null) active = MediaSource.RADIO
            return active
        }
        val retuned = frequencyKhz != 0 && radioKhz != 0 && frequencyKhz != radioKhz
        val started = playing && (!radioPlaying || retuned)
        radioKnown = true
        radioPlaying = playing
        if (frequencyKhz != 0) radioKhz = frequencyKhz
        when {
            started -> active = MediaSource.RADIO
            active == null -> active = MediaSource.RADIO
            active == MediaSource.RADIO && !playing && phonePlaying -> active = MediaSource.PHONE
        }
        return active
    }

    /** The phone's latest play state over Android Auto. */
    fun onPhone(playing: Boolean): MediaSource? {
        val started = playing && !phonePlaying
        phoneKnown = true
        phonePlaying = playing
        when {
            started -> active = MediaSource.PHONE
            active == null -> active = MediaSource.PHONE
            active == MediaSource.PHONE && !playing && radioKnown && radioPlaying -> active = MediaSource.RADIO
        }
        return active
    }

    /** The Android Auto session ended: back to the radio when there is one. */
    fun onPhoneGone(): MediaSource? {
        phoneKnown = false
        phonePlaying = false
        if (active == MediaSource.PHONE) active = if (radioKnown) MediaSource.RADIO else null
        return active
    }
}
