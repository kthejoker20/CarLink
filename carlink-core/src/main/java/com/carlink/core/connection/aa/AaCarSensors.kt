package com.carlink.core.connection.aa

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.util.Log
import androidx.core.content.ContextCompat
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.ev.ProtoWriter
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.math.roundToInt

/**
 * ":aa" process, fork-only: the car sensors CarLink gives Android Auto, in front of [AaVehicleEnergy]
 * (which keeps the EV sensors).
 *
 * Adds Android Auto's ENVIRONMENT sensor (SensorType 11, `SensorBatch.enviorment_data`) with the car's
 * outside temperature on HCN stereos. Their CarInfo app (com.hcn.autocan) broadcasts it as text in the
 * stereo's unit ("41℉", "5℃") each time its CAN box sends a new reading, and "" when it starts; nothing
 * can ask for the current one, so the last reading is kept in prefs for the next session.
 *
 * - Announced only on a stereo that has CarInfo, so nothing changes elsewhere.
 * - When the phone starts the sensor, the last reading goes out at once, then each new reading, and the
 *   last one again every [RESEND_MILLIS].
 * - Whether Android Auto shows it anywhere is what this tries out (DiAuto's proto marks the sensor
 *   "not yet supported", meaning nobody had sent it).
 */
object AaCarSensors : HostIntegration.VehicleEnergy {
    private const val TAG = "CarLink-AA-Sensors"
    /** Android Auto's SensorType number and `SensorBatch` field for ENVIRONMENT. */
    internal const val SENSOR_ENVIRONMENT = 11
    private const val CARINFO_PACKAGE = "com.hcn.autocan"
    private const val ACTION_OUTSIDE_TEMP = "hcn.air.outdoor_temp"
    private const val EXTRA_OUTSIDE_TEMP = "hcn.air.extra.outdoor_temp"
    private const val PREFS = "carlink_aa_car_sensors"
    private const val KEY_OUTSIDE_MILLI_C = "outside_milli_c"
    const val RESEND_MILLIS = 60_000L

    private var app: Context? = null
    @Volatile private var hasCarInfo = false
    /** The last outside temperature in thousandths of a °C, or null before the first reading. */
    @Volatile private var outsideMilliC: Int? = null
    private var sender: ((Int, ByteArray) -> Boolean)? = null
    private var resendStarted = false
    private val resend = Executors.newSingleThreadScheduledExecutor { Thread(it, "carlink-aa-sensors").apply { isDaemon = true } }

    /** From [AaEngineHooks.install]: start listening, and put this in front of the EV sensors. */
    fun install(context: Context) {
        val appContext = context.applicationContext
        app = appContext
        hasCarInfo = runCatching { appContext.packageManager.getPackageInfo(CARINFO_PACKAGE, 0); true }.getOrDefault(false)
        HostIntegration.vehicleEnergy = this
        if (!hasCarInfo) return
        val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (prefs.contains(KEY_OUTSIDE_MILLI_C)) outsideMilliC = prefs.getInt(KEY_OUTSIDE_MILLI_C, 0)
        // Exported: it comes from another app.
        ContextCompat.registerReceiver(appContext, object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val text = intent.getStringExtra(EXTRA_OUTSIDE_TEMP)
                val milliC = parseMilliC(text) ?: return
                Log.i(TAG, "outside temperature \"$text\" = ${milliC / 1000.0} °C")
                if (milliC == outsideMilliC) return
                outsideMilliC = milliC
                prefs.edit().putInt(KEY_OUTSIDE_MILLI_C, milliC).apply()
                send()
            }
        }, IntentFilter(ACTION_OUTSIDE_TEMP), ContextCompat.RECEIVER_EXPORTED)
        Log.i(TAG, "listening for the outside temperature; last ${outsideMilliC?.let { "${it / 1000.0} °C" } ?: "none yet"}")
    }

    override fun discovery(): HostIntegration.EvDiscovery? {
        synchronized(this) { sender = null } // a new transport: the old sender is dead
        val ev = AaVehicleEnergy.discovery()
        if (!hasCarInfo) return ev
        Log.i(TAG, "announcing the ENVIRONMENT sensor (outside temperature)")
        return HostIntegration.EvDiscovery(
            (ev?.sensorTypes ?: intArrayOf()) + SENSOR_ENVIRONMENT,
            ev?.fuelTypes ?: intArrayOf(),
            ev?.connectorTypes ?: intArrayOf(),
        )
    }

    override fun onSensorStarted(type: Int, send: (type: Int, sensorBatch: ByteArray) -> Boolean) {
        AaVehicleEnergy.onSensorStarted(type, send)
        if (type != SENSOR_ENVIRONMENT || !hasCarInfo) return
        synchronized(this) {
            sender = send
            if (!resendStarted) {
                resendStarted = true
                resend.scheduleWithFixedDelay({ runCatching { send() } }, RESEND_MILLIS, RESEND_MILLIS, TimeUnit.MILLISECONDS)
            }
        }
        Log.i(TAG, "the phone started the ENVIRONMENT sensor")
        send()
    }

    @Synchronized
    private fun send() {
        val to = sender ?: return
        val milliC = outsideMilliC ?: return
        val sent = to(SENSOR_ENVIRONMENT, batch(milliC))
        Log.d(TAG, "outside ${milliC / 1000.0} °C ${if (sent) "sent" else "not sent (transport gone)"}")
    }

    /** The encoded `SensorBatch` with one EnvironmentData (internal for tests). */
    internal fun batch(milliC: Int): ByteArray = ProtoWriter().apply {
        message(SENSOR_ENVIRONMENT) { int32(1, milliC) } // temperature_e3
    }.toByteArray()

    /** "41℉", "-3℃", "5 °C", "41ºF" → thousandths of a °C; null for "" or anything else (internal for tests). */
    internal fun parseMilliC(text: String?): Int? {
        val t = text?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val number = Regex("""-?\d+(\.\d+)?""").find(t)?.value?.toDoubleOrNull() ?: return null
        val fahrenheit = t.contains('℉') || Regex("""[°º]?\s*F\b""").containsMatchIn(t)
        val celsius = if (fahrenheit) (number - 32.0) / 1.8 else number
        if (celsius < -60 || celsius > 70) return null
        return (celsius * 1000).roundToInt()
    }
}
