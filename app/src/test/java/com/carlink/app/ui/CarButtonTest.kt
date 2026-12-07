package com.carlink.app.ui

import android.app.Application
import android.content.Intent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The car tile in CarPlay / Android Auto opens Settings (Back from there goes to Home, #130). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class CarButtonTest {
    @Test fun theStereoLauncherIconReturnsToTheLiveProjection() {
        val launcher = setOf(Intent.CATEGORY_LAUNCHER)
        assertTrue(launcherReturnsToProjection(Intent.ACTION_MAIN, launcher, hasPage = false, live = true))
        assertTrue("car-dock button", launcherReturnsToProjection(Intent.ACTION_MAIN, setOf(Intent.CATEGORY_CAR_DOCK), hasPage = false, live = true))
        assertFalse("nothing is connected", launcherReturnsToProjection(Intent.ACTION_MAIN, launcher, hasPage = false, live = false))
        assertFalse("the switcher's CarLink button", launcherReturnsToProjection(null, null, hasPage = false, live = true))
        assertFalse("the car tile opens Settings", launcherReturnsToProjection(null, null, hasPage = true, live = true))
    }

    @Test fun updateOffersNeverCoverSetupSettingsOrDiagnostics() {
        assertEquals(setOf(Route.HOME, Route.ABOUT), Route.entries.filter { offersUpdateOn(it) }.toSet())
    }

    @Test fun carSettingsIntentOpensHomeOnTheSettingsPage() {
        val intent = HomeActivity.carSettingsIntent(RuntimeEnvironment.getApplication())
        assertEquals(HomeActivity::class.java.name, intent.component?.className)
        assertEquals("settings", intent.getStringExtra("page"))
        assertTrue(intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK != 0)
    }
}
