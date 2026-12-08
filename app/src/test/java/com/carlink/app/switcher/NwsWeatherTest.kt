package com.carlink.app.switcher

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Fork: real api.weather.gov answers for Milwaukee, 2026-12-08 afternoon (trimmed to the fields used). */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = android.app.Application::class)
class NwsWeatherTest {
    private fun json(name: String) = JSONObject(javaClass.getResource("/weather/$name")!!.readText())

    @Test
    fun daysPairEachDayWithTheNightAfter() {
        val days = NwsWeather.parseDays(json("forecast.json"), today = "2026-12-08")
        assertEquals(5, days.size)
        assertEquals("Today", days[0].name)
        assertEquals(45, days[0].high)
        assertEquals(30, days[0].low)
        assertEquals("Wed", days[1].name)
    }

    @Test
    fun aForecastStartingAtNightBeginsWithTonight() {
        val all = json("forecast.json")
        val periods = all.getJSONObject("properties").getJSONArray("periods")
        periods.remove(0)
        val days = NwsWeather.parseDays(all, today = "2026-12-08")
        assertEquals("Tonight", days[0].name)
        assertNull(days[0].high)
        assertEquals(30, days[0].low)
        assertEquals(6, days.size)
    }

    @Test
    fun hoursStartWithTheOneUnderWay() {
        // 15:30 Central = 21:30 UTC: the 3 PM hour is still on.
        val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).parse("2026-12-08T15:30:00-06:00")!!.time
        val hours = NwsWeather.parseHours(json("hourly.json"), now, is24h = false)
        assertEquals(24, hours.size)
        assertEquals("3 PM", hours[0].time)
        assertEquals("4 PM", hours[1].time)
        assertEquals("15:00", NwsWeather.parseHours(json("hourly.json"), now, is24h = true)[0].time)
        // An hour already over is left out.
        val later = now + 3_600_000L
        assertEquals("4 PM", NwsWeather.parseHours(json("hourly.json"), later, is24h = false)[0].time)
    }

    @Test
    fun theClockBoxIsTheWeatherZone() {
        // A 460 × 90 bar: the clock box is the last ~108 px.
        assertTrue(barWeatherZone(440f, 460, 90))
        assertTrue(barWeatherZone(360f, 460, 90))
        assertFalse(barWeatherZone(300f, 460, 90))
        assertFalse(barWeatherZone(40f, 460, 90))
    }
}
