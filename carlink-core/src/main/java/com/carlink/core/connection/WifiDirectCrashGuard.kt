package com.carlink.core.connection

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.carlink.core.diagnostics.EventLog

/**
 * Stops Automatic choosing Wi-Fi Direct on a stereo whose own firmware dies of it.
 *
 * An Alps MT8163 unit (tb8163p3_bsp, Android 9) took its whole system down about 20 s into every
 * wireless Android Auto session: its WifiP2pService threw a NullPointerException in
 * `GroupCreatedState.processMessage` (writing `WifiP2pDevice.interfaceAddress` on a null device),
 * which runs inside system_server, so Android restarted under CarLink. CarLink's own logs ended
 * mid-session with no error; only the stereo's bug report showed it (2026-12-02). The car hotspot
 * worked on the same unit.
 *
 * How it is seen without system logs: every app process is a child of zygote, and zygote restarts
 * with system_server. A session that connected on Wi-Fi Direct leaves a marker (zygote's pid,
 * the time since boot, the boot count); the next start of the main process finds it. Zygote's pid changed, the
 * device did not reboot (the time since boot only grew) and the marker was recent: the system died
 * under the session (a real reboot, as when the car is switched off, raises the boot count and
 * does not count). [STRIKES] of those within [STRIKE_WINDOW_MILLIS] block Wi-Fi Direct for
 * Automatic ([WifiDirectSupport.supported]) on this firmware. A driver who picks Wi-Fi Direct
 * still gets it. A firmware update (another build fingerprint) or a Wi-Fi Direct session that
 * stayed up for [PROVEN_MILLIS] lifts the block.
 */
object WifiDirectCrashGuard {
    const val STRIKES = 2
    const val STRIKE_WINDOW_MILLIS = 24 * 60 * 60 * 1000L
    /** How soon after the marker the restart must come to count; the unit restarted CarLink ~40 s after connecting. */
    const val RECENT_MILLIS = 3 * 60 * 1000L
    /** A Wi-Fi Direct session that lasted this long shows the firmware copes. */
    const val PROVEN_MILLIS = 5 * 60 * 1000L

    private const val PREFS = "carlink_wifi_direct_crash"
    private const val KEY_ZYGOTE = "marker_zygote"
    private const val KEY_ELAPSED = "marker_elapsed"
    private const val KEY_BOOT = "marker_boot"
    private const val KEY_STRIKES = "strikes"
    private const val KEY_BLOCKED_BUILD = "blocked_build"
    private const val KEY_NOTICE = "notice_pending"

    /** What a connected Wi-Fi Direct session left behind. */
    data class Marker(val zygotePid: Int, val elapsedMillis: Long, val bootCount: Int = -1)

    /** True when the system died under the session that left [marker]: see the class comment. */
    fun systemDied(marker: Marker, zygotePidNow: Int, elapsedNow: Long, bootCountNow: Int = -1): Boolean =
        zygotePidNow > 0 && marker.zygotePid > 0 && zygotePidNow != marker.zygotePid &&
            // A real reboot (the car switched off and on) also restarts zygote: the boot count tells them apart.
            (marker.bootCount < 0 || bootCountNow < 0 || marker.bootCount == bootCountNow) &&
            elapsedNow >= marker.elapsedMillis && elapsedNow - marker.elapsedMillis <= RECENT_MILLIS

    /** The strike times kept after adding [now]: only those inside the window. */
    fun strikesAfter(previous: List<Long>, now: Long): List<Long> =
        (previous + now).filter { now - it in 0..STRIKE_WINDOW_MILLIS }.takeLast(STRIKES)

    /**
     * True after the system died under a Wi-Fi Direct session, until the driver answers Home's
     * "Wi-Fi Direct restarted this stereo" dialog (which offers the car hotspot) or Wi-Fi Direct proves itself.
     */
    fun noticePending(context: Context): Boolean = prefs(context).getBoolean(KEY_NOTICE, false)

    /** The driver answered the dialog: it does not come back until the next restart under Wi-Fi Direct. */
    fun dismissNotice(context: Context) = prefs(context).edit().remove(KEY_NOTICE).apply()

    /** True when Automatic must skip Wi-Fi Direct on this firmware. */
    fun blocks(context: Context): Boolean = prefs(context).getString(KEY_BLOCKED_BUILD, null) == Build.FINGERPRINT

    /** A session connected on Wi-Fi Direct: leave the marker. */
    fun connected(context: Context) {
        prefs(context).edit().putInt(KEY_ZYGOTE, zygotePid()).putLong(KEY_ELAPSED, SystemClock.elapsedRealtime())
            .putInt(KEY_BOOT, bootCount(context)).apply()
    }

    /** The session ended while this process ran: the system did not die under it. */
    fun ended(context: Context) {
        val p = prefs(context)
        if (!p.contains(KEY_ELAPSED)) return
        val lasted = SystemClock.elapsedRealtime() - p.getLong(KEY_ELAPSED, 0)
        val edit = p.edit().remove(KEY_ZYGOTE).remove(KEY_ELAPSED).remove(KEY_BOOT)
        if (lasted >= PROVEN_MILLIS) {
            edit.remove(KEY_STRIKES).remove(KEY_NOTICE)
            if (p.contains(KEY_BLOCKED_BUILD)) {
                edit.remove(KEY_BLOCKED_BUILD)
                EventLog.add("CarLink", "Wi-Fi Direct stayed up ${lasted / 1000} s; Automatic may use it again")
            }
        }
        edit.apply()
    }

    /** At the main process's start: did the system die under the last Wi-Fi Direct session? */
    fun checkAfterStart(context: Context) = checkAfterStart(context, zygotePid(), SystemClock.elapsedRealtime(), bootCount(context))

    /** [checkAfterStart] with the process facts given (tests). */
    internal fun checkAfterStart(context: Context, zygotePidNow: Int, elapsedNow: Long, bootCountNow: Int) {
        val p = prefs(context)
        if (!p.contains(KEY_ELAPSED)) return
        val marker = Marker(p.getInt(KEY_ZYGOTE, -1), p.getLong(KEY_ELAPSED, 0), p.getInt(KEY_BOOT, -1))
        val edit = p.edit().remove(KEY_ZYGOTE).remove(KEY_ELAPSED).remove(KEY_BOOT)
        if (!systemDied(marker, zygotePidNow, elapsedNow, bootCountNow)) {
            edit.apply()
            return
        }
        val previous = p.getString(KEY_STRIKES, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }
        val strikes = strikesAfter(previous, System.currentTimeMillis())
        edit.putString(KEY_STRIKES, strikes.joinToString(",")).putBoolean(KEY_NOTICE, true)
        if (strikes.size >= STRIKES && p.getString(KEY_BLOCKED_BUILD, null) != Build.FINGERPRINT) {
            edit.putString(KEY_BLOCKED_BUILD, Build.FINGERPRINT)
            EventLog.add("CarLink", "this stereo's system restarted during Wi-Fi Direct ${strikes.size} times; " +
                "Automatic skips Wi-Fi Direct on this firmware from now on")
        } else {
            EventLog.add("CarLink", "this stereo's system restarted during a Wi-Fi Direct session (${strikes.size} of $STRIKES)")
        }
        edit.apply()
        // The stereo just came back from the restart; Home may not be on screen, so say it now as well.
        runCatching {
            android.widget.Toast.makeText(context.applicationContext, com.carlink.core.R.string.carlink_core_wifi_direct_restarted,
                android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** Android's boot count: it grows on a real boot, not when only the system restarts. -1 when unknown. */
    private fun bootCount(context: Context): Int =
        runCatching { android.provider.Settings.Global.getInt(context.contentResolver, android.provider.Settings.Global.BOOT_COUNT, -1) }
            .getOrDefault(-1)

    private fun zygotePid(): Int = runCatching { android.system.Os.getppid() }.getOrDefault(-1)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
