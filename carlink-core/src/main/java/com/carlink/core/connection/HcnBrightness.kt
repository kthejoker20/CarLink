package com.carlink.core.connection

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import com.andrerinas.openheadunit.HostIntegration
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.CoagentUnit

/**
 * HCN head units (MT8163 "alps tb8163p3_bsp", com.hcn.* system apps) publish no headlight key, but
 * switch `Settings.System screen_brightness` between their `day_screen_brightness` and
 * `night_screen_brightness` levels when the headlights go on and off (2026-12-06, a 07-13 Equinox on
 * a SimpleSoft CAN box: 255 and 10, within a second of the switch, three times out of three).
 *
 * Kept off every other unit: it needs the HCN firmware (one of [MARKER_PACKAGES]), both levels
 * present and different, and no FYT/Joying, Coagent or SETTING_SCREEN_ILL signal. And it is trusted
 * only once this unit has been seen jumping straight from the day level to the night level
 * ([NIGHT_SEEN]): the firmware does that in one write when the lights come on (probe log 2026-12-06:
 * 255 to 10 with nothing between), while a drag of the brightness slider passes through the levels in
 * between. An HCN stereo whose headlight wire is not connected keeps Automatic's sunrise/sunset.
 */
internal object HcnBrightness {
    const val KEY = "screen_brightness"
    const val DAY_KEY = "day_screen_brightness"
    const val NIGHT_KEY = "night_screen_brightness"
    private val MARKER_PACKAGES = listOf("com.hcn.autosetting", "com.hcn.autocan")
    private const val PREFS = "carlink_hcn_lights"
    private const val NIGHT_SEEN = "night_level_seen"

    private fun int(context: Context, key: String): Int? =
        runCatching { Settings.System.getString(context.contentResolver, key) }.getOrNull()?.trim()?.toIntOrNull()

    private fun hcnFirmware(context: Context): Boolean = MARKER_PACKAGES.any {
        runCatching { context.packageManager.getPackageInfo(it, 0) }.isSuccess
    }

    /**
     * The part of [eligible] that cannot change while CarLink runs (which firmware apps are installed),
     * worked out once per process: the brightness observer asks on every step of a slider drag, on the
     * main thread. Only settings reads stay live.
     */
    @Volatile private var firmware: Boolean? = null

    private fun firmwareFits(context: Context): Boolean = firmware ?: (hcnFirmware(context) &&
        !HeadUnitSignals.isStereo(context) && !CoagentUnit.present(context)).also { firmware = it }

    /** An HCN unit with two different levels and no firmware-specific or SETTING_SCREEN_ILL signal. */
    fun eligible(context: Context): Boolean {
        val day = int(context, DAY_KEY) ?: return false
        val night = int(context, NIGHT_KEY) ?: return false
        // With no FYT/Joying or Coagent firmware, ScreenIll.present is just "its key exists".
        return day != night && firmwareFits(context) && !ScreenIll.keyExists(context)
    }

    /**
     * An HCN unit with both level keys, whatever their values, and no firmware-specific or
     * SETTING_SCREEN_ILL signal: the units [eligible] is about, before it looks at the values.
     */
    fun hcnUnit(context: Context): Boolean =
        int(context, DAY_KEY) != null && int(context, NIGHT_KEY) != null && firmwareFits(context) && !ScreenIll.keyExists(context)

    // Fork-only (personal build): equal day and night levels.
    private const val ASKED_WRITE = "asked_write_settings"

    /** The level both keys hold when they are equal on an HCN unit, else null. */
    fun equalLevel(context: Context): Int? {
        val day = int(context, DAY_KEY) ?: return null
        return if (day == int(context, NIGHT_KEY) && hcnUnit(context)) day else null
    }

    /** "Modify system settings" is allowed. Swapped in tests (Robolectric has no shadow for it). */
    @Volatile internal var canWrite: (Context) -> Boolean = { Settings.System.canWrite(it) }

    /** How long the firmware gets to save a nudge before the levels are looked at again. */
    const val SETTLE_MS = 3_000L

    /** When the last nudge was made (elapsedRealtime), so a start twice in a row nudges once. */
    @Volatile private var nudgedAt: Long? = null

    /** An equal level the firmware did not save a nudge for: not tried again until the levels change. */
    @Volatile private var gaveUpLevel: Int? = null

    /** One step from [current]: down, or up when already at the bottom. */
    fun nudgeFrom(current: Int): Int = if (current > 1) current - 1 else current + 1

    /**
     * When the day and night levels are equal (the stereo's slider at its floor for both, 2026-12-07)
     * the headlights move nothing and no app can see them. Moving `screen_brightness` by one step does
     * what the slider does: the firmware saves it as the level of whichever mode is on (probe log
     * 2026-12-07: 10 -> 9 saved night 9 at once, then the lights switched 10 <-> 8). With the lights
     * off it saves the day level instead; either way the two differ by one step, which is all
     * [nightFrom] needs. Needs "Modify system settings": without it, asks once, then only logs.
     */
    fun separateEqualLevels(context: Context): Boolean {
        val level = equalLevel(context) ?: run {
            gaveUpLevel = null // they differ (or this is no HCN unit): a later equal pair is tried afresh
            return false
        }
        if (level == gaveUpLevel) return false
        val now = SystemClock.elapsedRealtime()
        nudgedAt?.let { if (now - it < SETTLE_MS) return false }
        val app = context.applicationContext
        if (!canWrite(app)) {
            EventLog.add("CarLink", "stereo: day and night levels are equal ($level), so the headlights can't be seen; " +
                "allow Modify system settings for CarLink to fix it")
            if (!prefs(app).getBoolean(ASKED_WRITE, false)) {
                prefs(app).edit().putBoolean(ASKED_WRITE, true).apply()
                runCatching {
                    app.startActivity(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:${app.packageName}"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            return false
        }
        val from = int(app, KEY) ?: level
        val to = nudgeFrom(from)
        val ok = runCatching { Settings.System.putInt(app.contentResolver, KEY, to) }.getOrDefault(false)
        EventLog.add("CarLink", "stereo: day and night levels were equal ($level): screen brightness $from -> $to" +
            if (ok) "" else " failed")
        if (!ok) return false
        nudgedAt = now
        // A firmware that does not save it would leave them equal, and every start would dim the
        // screen one more step: check once, then leave this pair alone.
        Handler(Looper.getMainLooper()).postDelayed({
            if (equalLevel(app) == level) {
                gaveUpLevel = level
                EventLog.add("CarLink", "stereo: the levels are still equal ($level): the stereo didn't save the step; " +
                    "not trying again until the levels change")
            }
        }, SETTLE_MS)
        return true
    }

    /** The last screen level [lightsNight] read in this process, while the unit is not yet trusted. */
    @Volatile private var lastLevel: Int? = null

    /** Tests only: forget what this process worked out. */
    internal fun resetForTest() {
        firmware = null
        lastLevel = null
        nudgedAt = null
        gaveUpLevel = null
    }

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** This unit has been seen switching to the night level by itself: its headlight wire works. */
    fun nightSeen(context: Context): Boolean = prefs(context).getBoolean(NIGHT_SEEN, false)

    /**
     * Night when the screen is at the night level, day at the day level. A level the driver moved by
     * hand counts as whichever of the two it is nearer, so it never reads as "no signal".
     */
    fun nightFrom(current: Int?, day: Int?, night: Int?): Boolean? {
        if (current == null || day == null || night == null || day == night) return null
        return Math.abs(current - night) < Math.abs(current - day)
    }

    private fun read(context: Context): Boolean? =
        nightFrom(int(context, KEY), int(context, DAY_KEY), int(context, NIGHT_KEY))

    /**
     * The lights, or null off HCN units and until the unit is trusted. A read of exactly the night level
     * right after one of exactly the day level marks the unit as wired; a level moved by hand, or a
     * slider dragged down to the night level through the values between, does not.
     */
    fun lightsNight(context: Context): Boolean? {
        if (!eligible(context)) return null
        if (!nightSeen(context)) {
            val now = int(context, KEY)
            val before = lastLevel
            lastLevel = now
            if (now == null || before != int(context, DAY_KEY) || now != int(context, NIGHT_KEY)) return null
            prefs(context).edit().putBoolean(NIGHT_SEEN, true).apply()
        }
        return read(context)
    }

    /**
     * Both processes, on an HCN unit: Android Auto's car-signal mode follows screen_brightness and asks
     * [read]. It only runs that mode when the main process found a signal ([lightsNight] non-null).
     */
    fun install(context: Context) {
        val app = context.applicationContext
        if (!eligible(app)) return
        HostIntegration.carSignalKey = KEY
        HostIntegration.carSignalNight = { read(it) }
    }
}
