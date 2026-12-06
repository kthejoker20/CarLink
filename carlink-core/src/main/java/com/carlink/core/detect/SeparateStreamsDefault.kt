package com.carlink.core.detect

import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import java.util.Locale

/**
 * The default of Android Auto's "Separate audio streams" (DiAuto's `separate-audio-streams`) where the driver
 * saved no choice. On for car stereos (the driver's decision, 2026-12-02: directions get their own stream and
 * knob level). Off on a phone or tablet with an earpiece: separate streams put directions on the call stream,
 * which Android plays through the earpiece, quietly, when nothing is plugged in.
 *
 * A handset is told by its hardware, not by auto-rotate (which [HeadUnitDetector.handheld] reads and the
 * driver can change), so the default does not flip under a saved setup. Many stereo builds list an earpiece in
 * their audio configuration (copied from a tablet's), so the earpiece alone does not decide.
 */
object SeparateStreamsDefault {
    @Volatile private var cached: Boolean? = null

    fun of(context: Context): Boolean = cached ?: compute(context.applicationContext).also { cached = it }

    internal fun decide(handset: Boolean, earpiece: Boolean): Boolean = !(handset && earpiece)

    private fun compute(ctx: Context): Boolean = runCatching {
        ScreenType.forcedHandheld?.let { if (!it) return@runCatching true } // the driver's Screen type: a car display
        val pm = ctx.packageManager
        if (pm.hasSystemFeature(PackageManager.FEATURE_AUTOMOTIVE)) return@runCatching true
        if ("byd" in "${Build.MANUFACTURER} ${Build.BRAND}".lowercase(Locale.ROOT)) return@runCatching true
        // A real accelerometer (a stereo's feature list is often a tablet's, its sensors are not) and a phone
        // radio or a battery.
        val sensors = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
        val handset = sensors?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER) != null &&
            (pm.hasSystemFeature(PackageManager.FEATURE_TELEPHONY) || HeadUnitDetector.hasBattery(ctx))
        val earpiece = ctx.getSystemService(AudioManager::class.java)?.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .orEmpty().any { it.type == AudioDeviceInfo.TYPE_BUILTIN_EARPIECE }
        decide(handset, earpiece)
    }.getOrDefault(true)
}
