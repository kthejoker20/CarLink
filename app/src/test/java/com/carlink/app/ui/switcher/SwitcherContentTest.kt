package com.carlink.app.ui.switcher

import android.view.KeyEvent
import com.carlink.app.R
import com.carlink.app.switcher.PanelKey
import com.carlink.app.switcher.panelKey
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.settings.WheelAction
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** What the floating switcher's panel and button show for each session state, and what the wheel does in the panel. */
class SwitcherContentTest {
    private val connected = LinkState(LinkStage.CONNECTED, Engine.CARPLAY, phoneName = "Ayush’s iPhone", step = 4, stepCount = 4)

    @Test fun connectedShowsTheSessionAndAGreenDot() {
        assertEquals(SwitcherContent(SwitcherStatus.OK, SwitcherBody.SESSION, SwitchRow.NONE), switcherContent(connected, 0))
        assertEquals(SwitchRow.ONE, switcherContent(connected, 1).switchRow)
        // Several other phones: one row that opens the list, so the panel never needs to scroll.
        assertEquals(SwitchRow.LIST, switcherContent(connected, 3).switchRow)
    }

    @Test fun reconnectingShowsTheStepsAndAnAmberDot() {
        for (stage in listOf(LinkStage.WAITING, LinkStage.CONNECTING)) {
            val content = switcherContent(connected.copy(stage = stage, step = 3), otherPhones = 2)
            assertEquals(SwitcherStatus.WARN, content.status)
            assertEquals(SwitcherBody.STEPS, content.body)
            assertEquals("the steps need the room", SwitchRow.NONE, content.switchRow)
        }
    }

    @Test fun aStoppedPictureShowsTheProblemAndARedDot() {
        val content = switcherContent(connected.copy(stage = LinkStage.FAILED), otherPhones = 1)
        assertEquals(SwitcherContent(SwitcherStatus.ERR, SwitcherBody.PROBLEM, SwitchRow.NONE), content)
    }

    @Test fun aWaitingQuestionTurnsTheDotBlue() {
        assertEquals(SwitcherStatus.LIVE, switcherContent(connected, 0, prompting = true).status)
        assertEquals(SwitcherStatus.LIVE, switcherContent(connected.copy(stage = LinkStage.FAILED), 0, prompting = true).status)
    }

    @Test fun theButtonShowsTheRunningPhone() {
        assertEquals(R.drawable.carlink_ic_iphone, switcherIcon(Engine.CARPLAY).res)
        assertEquals(R.drawable.carlink_ic_radio, switcherIcon(Engine.ANDROID_AUTO).res)
        // Before the session knows its engine: CarLink's own mark.
        assertNull(switcherIcon(null).res)
    }

    @Test fun theWheelInThePanel() {
        val knob = mapOf(WheelAction.CARLINK to 300, WheelAction.LEFT to 401, WheelAction.RIGHT to 402, WheelAction.SELECT to 403)
        assertEquals(PanelKey.Close, panelKey(knob, 300))
        assertEquals(PanelKey.Back, panelKey(knob, KeyEvent.KEYCODE_BACK))
        // A knob that only turns walks the panel's stops in order; its learned select presses the focused one.
        assertEquals(PanelKey.Step(-1), panelKey(knob, 401))
        assertEquals(PanelKey.Step(1), panelKey(knob, 402))
        assertEquals(PanelKey.As(KeyEvent.KEYCODE_DPAD_CENTER), panelKey(knob, 403))
        assertEquals(PanelKey.Pass, panelKey(knob, KeyEvent.KEYCODE_DPAD_DOWN))
        // A four-way pad keeps its directions.
        val pad = mapOf(WheelAction.UP to 501, WheelAction.DOWN to 502, WheelAction.LEFT to 503, WheelAction.BACK to KeyEvent.KEYCODE_BACK)
        assertEquals(PanelKey.As(KeyEvent.KEYCODE_DPAD_UP), panelKey(pad, 501))
        assertEquals(PanelKey.As(KeyEvent.KEYCODE_DPAD_LEFT), panelKey(pad, 503))
        assertEquals(PanelKey.Pass, panelKey(emptyMap(), 300))
    }

    @Test fun theDimmersLevelsMatchTheRowAndNeverBlockTouches() {
        // Off · 1 · 2 · 3 in the panel.
        assertEquals(4, com.carlink.app.switcher.ScreenDimmer.ALPHAS.size)
        assertEquals(0f, com.carlink.app.switcher.ScreenDimmer.ALPHAS.first())
        // Android 12+ blocks touches under an untrusted overlay more opaque than 0.8.
        assertTrue(com.carlink.app.switcher.ScreenDimmer.ALPHAS.all { it <= 0.8f })
    }

    @Test fun buttonTemperatureIsTheNumberAndADegreeSign() {
        assertEquals("41°", buttonTemperature("41℉"))
        assertEquals("-5°", buttonTemperature("-5℃"))
        assertEquals("21°", buttonTemperature("21.5 °C"))
        assertNull(buttonTemperature(""))
        assertNull(buttonTemperature(null))
    }

    @Test fun barTemperatureKeepsTheUnit() {
        assertEquals("41°F", barTemperature("41℉"))
        assertEquals("30°F", barTemperature("30°F"))
        assertEquals("-5°C", barTemperature("-5 ℃"))
        assertEquals("21°", barTemperature("21"))
        assertNull(barTemperature(null))
    }

    @Test fun presetShowsItsNameElseItsFrequency() {
        assertEquals("The Rock", RadioPreset(96100, "The Rock").label)
        assertEquals("96.1", RadioPreset(96100).label)
        assertEquals("1010", RadioPreset(1010).frequency)
    }

    @Test fun aStationNamedOnlyByItsFrequencyIsNotRepeated() {
        assertEquals("96.1", NowPlaying(frequency = "96.1", station = "96.1", artist = "A", song = "B").subline)
        assertEquals("96.1", NowPlaying(frequency = "96.1", station = "96-1", artist = "A", song = "B").subline)
        assertEquals("96.1  The Rock", NowPlaying(frequency = "96.1", station = "The Rock", artist = "A", song = "B").subline)
        assertEquals("96.1", NowPlaying(frequency = "96.1", station = "96.1").headline)
    }

    @Test fun aPhoneSongShowsItsAppUnderneath() {
        val spotify = NowPlaying(artist = "Pantera", song = "Walk", source = "Spotify", band = "")
        assertEquals("Pantera — Walk", spotify.headline)
        assertEquals("Spotify", spotify.subline)
        // Before the phone names the song: the album, else the app, as the headline, and nothing repeated under it.
        assertEquals("iHeartRadio", NowPlaying(source = "iHeartRadio", band = "").headline)
        assertEquals("", NowPlaying(source = "iHeartRadio", band = "").subline)
        assertEquals("Vulgar Display", NowPlaying(album = "Vulgar Display", source = "Spotify").headline)
    }
}
