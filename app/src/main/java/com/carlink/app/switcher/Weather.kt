package com.carlink.app.switcher

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.util.Calendar
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Fork: the forecast for where the car is, from the US National Weather Service (api.weather.gov,
 * no key; it asks for a User-Agent naming the client). The driver asked for it behind the bar's clock.
 */

/** One hour: "3 PM", 44 (°F), "Sunny", 20 (% rain, null when not given). */
data class HourCast(val time: String, val temp: Int, val short: String, val precip: Int?, val isDay: Boolean = true)

/** One day: "Today"/"Wed" (or "Tonight" first, then [high] is null), °F, its forecast and rain chance. */
data class DayCast(val name: String, val high: Int?, val low: Int?, val short: String, val precip: Int?)

data class WeatherReport(
    val place: String,
    val hours: List<HourCast>,
    val days: List<DayCast>,
    /** The nearest NWS radar ("KMKX"). */
    val radarStation: String,
    val fetchedAt: Long,
    /** Where it was fetched for. */
    val lat: Double = 0.0,
    val lon: Double = 0.0,
)

/** What the weather screen shows. */
sealed interface WeatherUi {
    data object Locating : WeatherUi
    data object Loading : WeatherUi
    data object NoLocation : WeatherUi
    data object Failed : WeatherUi
    data class Ready(val report: WeatherReport) : WeatherUi
}

object NwsWeather {
    private const val UA = "CarLink-weather"
    /** The driver asked not to load the site: a forecast is fetched at start and every 30 minutes, reused between. */
    const val FRESH_MS = 30 * 60_000L
    private var cached: Pair<String, WeatherReport>? = null

    /** The last report fetched, or null. */
    val last: WeatherReport? get() = cached?.second

    /** The forecast for [lat],[lon] (a report under 30 minutes old for about the same spot is reused). */
    suspend fun report(lat: Double, lon: Double, is24h: Boolean): WeatherReport = withContext(Dispatchers.IO) {
        val key = String.format(Locale.US, "%.2f,%.2f", lat, lon)
        cached?.let { (k, r) -> if (k == key && System.currentTimeMillis() - r.fetchedAt < FRESH_MS) return@withContext r }
        val point = get("https://api.weather.gov/points/" + String.format(Locale.US, "%.4f,%.4f", lat, lon)).getJSONObject("properties")
        val rel = point.optJSONObject("relativeLocation")?.optJSONObject("properties")
        val place = listOfNotNull(rel?.optString("city")?.ifBlank { null }, rel?.optString("state")?.ifBlank { null }).joinToString(", ")
        val days = parseDays(get(point.getString("forecast")), today())
        val hours = parseHours(get(point.getString("forecastHourly")), System.currentTimeMillis(), is24h)
        WeatherReport(place, hours, days, point.optString("radarStation"), System.currentTimeMillis(), lat, lon).also { cached = key to it }
    }

    fun bytes(url: String, userAgent: String = UA): ByteArray {
        val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
            connectTimeout = 10_000; readTimeout = 20_000
            setRequestProperty("User-Agent", userAgent)
        }
        try {
            if (conn.responseCode !in 200..299) throw java.io.IOException("HTTP ${conn.responseCode} for $url")
            return conn.inputStream.use { it.readBytes() }
        } finally {
            conn.disconnect()
        }
    }

    private fun get(url: String) = JSONObject(String(bytes(url), Charsets.UTF_8))

    /** Metres between two positions. */
    fun distance(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float =
        FloatArray(1).also { Location.distanceBetween(lat1, lon1, lat2, lon2, it) }[0]

    private fun today(): String = Calendar.getInstance().let {
        String.format(Locale.US, "%04d-%02d-%02d", it.get(Calendar.YEAR), it.get(Calendar.MONTH) + 1, it.get(Calendar.DAY_OF_MONTH))
    }

    /** The next 24 hours from the hourly forecast, starting with the one under way at [now]. */
    fun parseHours(json: JSONObject, now: Long, is24h: Boolean): List<HourCast> {
        val periods = json.getJSONObject("properties").getJSONArray("periods")
        val out = ArrayList<HourCast>()
        for (i in 0 until periods.length()) {
            val p = periods.getJSONObject(i)
            val end = parseTime(p.optString("endTime"))
            if (end != null && end <= now) continue
            val hour = p.optString("startTime").substring(11, 13).toIntOrNull() ?: continue
            val time = if (is24h) String.format(Locale.US, "%02d:00", hour)
            else "${if (hour % 12 == 0) 12 else hour % 12} ${if (hour < 12) "AM" else "PM"}"
            out += HourCast(time, p.optInt("temperature"), p.optString("shortForecast"), precip(p), p.optBoolean("isDaytime", true))
            if (out.size == 24) break
        }
        return out
    }

    /**
     * Days from the 12-hour forecast: each daytime period with the night after it as its low; when
     * the forecast starts at night, "Tonight" first. Five days (plus that night).
     */
    fun parseDays(json: JSONObject, today: String): List<DayCast> {
        val periods = json.getJSONObject("properties").getJSONArray("periods")
        val out = ArrayList<DayCast>()
        var i = 0
        while (i < periods.length() && out.count { it.high != null } < 5) {
            val p = periods.getJSONObject(i)
            if (!p.optBoolean("isDaytime")) {
                if (out.isEmpty()) out += DayCast("Tonight", null, p.optInt("temperature"), p.optString("shortForecast"), precip(p))
                i++
                continue
            }
            val night = if (i + 1 < periods.length()) periods.getJSONObject(i + 1).takeIf { !it.optBoolean("isDaytime") } else null
            val date = p.optString("startTime").take(10)
            val rain = listOfNotNull(precip(p), night?.let { precip(it) }).maxOrNull()
            out += DayCast(dayName(date, today), p.optInt("temperature"), night?.optInt("temperature"), p.optString("shortForecast"), rain)
            i += if (night != null) 2 else 1
        }
        return out
    }

    private fun precip(p: JSONObject): Int? =
        p.optJSONObject("probabilityOfPrecipitation")?.let { if (it.isNull("value")) null else it.optInt("value") }

    private fun dayName(date: String, today: String): String {
        if (date == today) return "Today"
        val parts = date.split("-").mapNotNull { it.toIntOrNull() }
        if (parts.size != 3) return date
        val c = Calendar.getInstance().apply { clear(); set(parts[0], parts[1] - 1, parts[2]) }
        return arrayOf("Sun", "Mon", "Tue", "Wed", "Thu", "Fri", "Sat")[c.get(Calendar.DAY_OF_WEEK) - 1]
    }

    private fun parseTime(s: String): Long? = runCatching {
        java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", Locale.US).parse(s)?.time
    }.getOrNull()

    /** The car's position: the stereo's freshest known fix, else the first new one within [waitMs]; null without one. */
    @SuppressLint("MissingPermission")
    suspend fun location(context: Context, waitMs: Long = 15_000): Location? {
        val granted = listOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION)
            .any { ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED }
        if (!granted) return null
        val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager ?: return null
        val providers = runCatching { lm.getProviders(true) }.getOrDefault(emptyList())
        val last = providers.mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }.maxByOrNull { it.time }
        if (last != null && System.currentTimeMillis() - last.time < 6 * 3_600_000L) return last
        val fresh = withTimeoutOrNull(waitMs) {
            suspendCancellableCoroutine<Location?> { cont ->
                val listener = object : LocationListener {
                    override fun onLocationChanged(location: Location) {
                        runCatching { lm.removeUpdates(this) }
                        if (cont.isActive) cont.resume(location)
                    }
                    @Deprecated("Deprecated in Java")
                    override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
                    override fun onProviderEnabled(provider: String) {}
                    override fun onProviderDisabled(provider: String) {}
                }
                providers.filter { it != LocationManager.PASSIVE_PROVIDER }.forEach {
                    runCatching { lm.requestLocationUpdates(it, 0L, 0f, listener, Looper.getMainLooper()) }
                }
                cont.invokeOnCancellation { runCatching { lm.removeUpdates(listener) } }
            }
        }
        return fresh ?: last
    }
}
