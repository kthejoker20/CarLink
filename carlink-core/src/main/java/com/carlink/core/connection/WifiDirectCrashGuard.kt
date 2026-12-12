package com.carlink.core.connection

import android.content.Context
import android.os.Build
import android.os.SystemClock
import com.carlink.core.diagnostics.EventLog
import com.carlink.core.settings.WirelessPath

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
 * with system_server. A Wi-Fi Direct attempt leaves a marker when it starts (zygote's pid, the time
 * since boot, the kernel's boot id): on that unit the system mostly died while the phone was still
 * joining, 14 to 45 s after the start and before any picture, so a marker left only by a connected
 * session missed four restarts out of five (2026-12-03). The next start of the main process finds
 * the marker. Zygote's pid changed, the kernel is the same boot and the marker was recent: the system
 * died under the attempt ([Restart.SYSTEM]). Android's boot count cannot tell that from a reboot: it
 * also grows when only the system restarts (138 -> 139 on that unit), which made the first version of
 * this guard count nothing.
 *
 * A stereo can also go all the way down under the attempt (a kernel panic or its watchdog), and then
 * the boot id is new, as it is after the car was switched off and on. The clock tells those apart:
 * the marker keeps the wall-clock time of the attempt's start, and a boot that began within
 * [RECENT_MILLIS] of it is the stereo rebooting under the attempt ([Restart.REBOOT]). A car that was
 * parked comes back much later, and a stereo whose clock was not set at one of the two moments gives
 * a time that does not fit, so neither is counted.
 *
 * What a counted restart does, for both engines (the crash is in the system's Wi-Fi Direct service,
 * not in Android Auto):
 * - a system restart is this failure's own mark, so the first one blocks Wi-Fi Direct for Automatic
 *   ([WifiDirectSupport.supported]) on this firmware: before, the second attempt restarted the stereo
 *   again before anything was blocked;
 * - a reboot can also be the engine being cranked or the key being turned twice, so one only holds
 *   Automatic off Wi-Fi Direct for [HOLD_MILLIS] ([holdsOff]: the next start does not walk into the
 *   same reboot), and [STRIKES] of any kind within [STRIKE_WINDOW_MILLIS] block it.
 * A driver who picks Wi-Fi Direct still gets it, but each counted restart pauses automatic starts, so
 * the stereo does not walk straight into the next one before the driver can read Home's dialog. A
 * firmware update (another build fingerprint), a Wi-Fi Direct session that stayed up for
 * [PROVEN_MILLIS] or Diagnostics' "Try Wi-Fi Direct again" ([tryAgain]) lifts the block and the hold.
 *
 * Home's dialog ([noticePending]) comes with the block, or for a driver who chose Wi-Fi Direct by
 * hand, where nothing else would stop the loop; a held reboot only shows a toast. A marker that is
 * found but not counted is logged with the reason, so a false or a missed strike shows in a log.
 */
object WifiDirectCrashGuard {
    /** Counted restarts within [STRIKE_WINDOW_MILLIS] that block Wi-Fi Direct; a [Restart.SYSTEM] one blocks alone. */
    const val STRIKES = 2
    const val STRIKE_WINDOW_MILLIS = 24 * 60 * 60 * 1000L
    /** After a counted restart that did not block, Automatic leaves Wi-Fi Direct alone this long. */
    const val HOLD_MILLIS = 30 * 60 * 1000L
    /** How soon after the attempt started the restart must come to count; the unit was back 14 to 60 s after it. */
    const val RECENT_MILLIS = 3 * 60 * 1000L
    /** A Wi-Fi Direct session that lasted this long shows the firmware copes. */
    const val PROVEN_MILLIS = 5 * 60 * 1000L

    private const val PREFS = "carlink_wifi_direct_crash"
    private const val KEY_ZYGOTE = "marker_zygote"
    private const val KEY_ELAPSED = "marker_elapsed"
    private const val KEY_BOOT_ID = "marker_boot_id"
    private const val KEY_BOOT_WALL = "marker_boot_wall"
    private const val KEY_WALL = "marker_wall"
    private const val KEY_CONNECTED = "marker_connected_elapsed"
    /** Two starts of one boot agree on when the stereo booted (wall clock minus time since boot) within this. */
    private const val SAME_BOOT_SLACK_MILLIS = 60_000L
    private const val KEY_STRIKES = "strikes"
    private const val KEY_BLOCKED_BUILD = "blocked_build"
    private const val KEY_BLOCKED_SINCE = "blocked_since"
    private const val KEY_NOTICE = "notice_pending"

    /**
     * What a Wi-Fi Direct attempt left behind. [bootId] is the kernel's id of this boot (null where it
     * cannot be read); [bootWallMillis] the wall-clock time the stereo booted, the fallback (-1 unknown);
     * [wallMillis] the wall-clock time the marker was left (-1 unknown: a marker from an older version).
     */
    data class Marker(val zygotePid: Int, val elapsedMillis: Long, val bootId: String? = null, val bootWallMillis: Long = -1,
        val wallMillis: Long = -1)

    /** How the stereo went down under a Wi-Fi Direct attempt. */
    enum class Restart {
        /** Only Android's system restarted (the kernel kept running): the Wi-Fi Direct service's own crash. */
        SYSTEM,
        /** The whole stereo rebooted and was back within [RECENT_MILLIS] of the attempt's start. */
        REBOOT,
    }

    /** What a start that finds a marker makes of it: a counted [restart], or [why] it is not one (words for the log). */
    data class Verdict(val restart: Restart?, val why: String?)

    /** True when the stereo went down under the attempt that left [marker]: see the class comment. */
    fun systemDied(marker: Marker, now: Marker): Boolean = judge(marker, now).restart != null

    /** Why [marker] is not a strike, in words for the log; null when the stereo went down under its attempt. [now]: this start. */
    fun whyNotCounted(marker: Marker, now: Marker): String? = judge(marker, now).why

    /** The rule of the class comment. [now]: this start's facts. */
    fun judge(marker: Marker, now: Marker): Verdict {
        fun no(why: String) = Verdict(null, why)
        if (now.zygotePid <= 0 || marker.zygotePid <= 0) return no("the system's process id is unknown")
        if (now.zygotePid == marker.zygotePid) return no("the system kept running (same zygote ${now.zygotePid}): only CarLink restarted")
        // A reboot also restarts zygote: the kernel's boot id tells it from a system restart, with the clocks where it cannot be read.
        val rebooted = when {
            marker.bootId != null && now.bootId != null && marker.bootId != now.bootId -> "a new boot id"
            now.elapsedMillis < marker.elapsedMillis -> "the time since boot went back"
            (marker.bootId == null || now.bootId == null) && marker.bootWallMillis > 0 && now.bootWallMillis > 0 &&
                kotlin.math.abs(now.bootWallMillis - marker.bootWallMillis) > SAME_BOOT_SLACK_MILLIS -> "it booted at another time"
            else -> null
        }
        if (rebooted != null) {
            // The new boot began (wall clock) this long after the attempt started. Both times come from the
            // stereo's clock, which some units only set after a GPS or network fix: a time that does not fit is not counted.
            if (marker.wallMillis <= 0 || now.bootWallMillis <= 0) return no("the stereo rebooted ($rebooted) and the clock does not say how soon")
            val after = now.bootWallMillis - marker.wallMillis
            return when {
                after < -SAME_BOOT_SLACK_MILLIS -> no("the stereo rebooted ($rebooted) and its clock went back, so it does not say how soon")
                after > RECENT_MILLIS -> no("the stereo rebooted ($rebooted) ${after / 1000} s after the Wi-Fi Direct attempt started " +
                    "(it counts within ${RECENT_MILLIS / 1000} s): the car was switched off")
                else -> Verdict(Restart.REBOOT, null)
            }
        }
        val after = now.elapsedMillis - marker.elapsedMillis
        return if (after > RECENT_MILLIS) {
            no("the restart came ${after / 1000} s after the Wi-Fi Direct attempt started (it counts within ${RECENT_MILLIS / 1000} s)")
        } else Verdict(Restart.SYSTEM, null)
    }

    /** Pure rule, for tests: [strikes] counted restarts in the window, the newest of them [restart], block Wi-Fi Direct for Automatic. */
    fun blocksAfter(restart: Restart, strikes: Int): Boolean = restart == Restart.SYSTEM || strikes >= STRIKES

    /** Pure rule, for tests: a counted restart at [lastStrikeWall] still holds Automatic off Wi-Fi Direct at [nowWall] (wall clock). */
    fun holding(lastStrikeWall: Long?, nowWall: Long): Boolean = lastStrikeWall != null && nowWall - lastStrikeWall in 0..HOLD_MILLIS

    /** Pure rule, for tests: Home's dialog only once Automatic skips Wi-Fi Direct, or when the driver chose it by hand. */
    fun raisesNotice(blocked: Boolean, chosenByHand: Boolean): Boolean = blocked || chosenByHand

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

    /** True for [HOLD_MILLIS] after a counted restart that did not block: Automatic does not repeat the attempt at once. */
    fun holdsOff(context: Context): Boolean = holding(strikeTimes(prefs(context)).lastOrNull(), System.currentTimeMillis())

    /** True when Automatic leaves Wi-Fi Direct alone here: blocked on this firmware, or held after a restart. */
    fun skips(context: Context): Boolean = blocks(context) || holdsOff(context)

    private fun strikeTimes(p: android.content.SharedPreferences): List<Long> =
        p.getString(KEY_STRIKES, "").orEmpty().split(',').mapNotNull { it.toLongOrNull() }

    /** When Automatic stopped using Wi-Fi Direct here (wall clock), for Diagnostics; null while it is not blocked. */
    fun blockedSince(context: Context): Long? =
        if (blocks(context)) prefs(context).getLong(KEY_BLOCKED_SINCE, 0L) else null

    /** Diagnostics' "Try Wi-Fi Direct again": Automatic may use it; the count starts afresh, and the next counted restart is judged as the first. */
    fun tryAgain(context: Context) {
        prefs(context).edit().remove(KEY_BLOCKED_BUILD).remove(KEY_BLOCKED_SINCE).remove(KEY_STRIKES).remove(KEY_NOTICE).apply()
        EventLog.add("CarLink", "Wi-Fi Direct: the driver asked to try it again; Automatic may use it")
    }

    /** A Wi-Fi Direct attempt starts: leave the marker (the system may die before anything connects). */
    fun started(context: Context) {
        val m = here()
        prefs(context).edit().putInt(KEY_ZYGOTE, m.zygotePid).putLong(KEY_ELAPSED, m.elapsedMillis)
            .putString(KEY_BOOT_ID, m.bootId).putLong(KEY_BOOT_WALL, m.bootWallMillis).putLong(KEY_WALL, m.wallMillis)
            .remove(KEY_CONNECTED).apply()
    }

    /**
     * An attempt starts on [path] (null: USB). Wi-Fi Direct leaves the marker; any other path ends the
     * Wi-Fi Direct attempt before it (the next path starts without the session going idle), so a
     * restart during the hotspot or USB attempt is not counted against Wi-Fi Direct.
     */
    fun starting(context: Context, path: WirelessPath?) = if (path == WirelessPath.WIFI_DIRECT) started(context) else ended(context)

    /** The attempt connected: from here it can prove that the firmware copes ([PROVEN_MILLIS]). */
    fun connected(context: Context) {
        if (!prefs(context).contains(KEY_ELAPSED)) started(context)
        prefs(context).edit().putLong(KEY_CONNECTED, SystemClock.elapsedRealtime()).apply()
    }

    /** The attempt or session ended while this process ran: the system did not die under it. */
    fun ended(context: Context) {
        val p = prefs(context)
        if (!p.contains(KEY_ELAPSED)) return
        val lasted = if (p.contains(KEY_CONNECTED)) SystemClock.elapsedRealtime() - p.getLong(KEY_CONNECTED, 0) else 0L
        val edit = clearMarker(p.edit())
        if (lasted >= PROVEN_MILLIS) {
            edit.remove(KEY_STRIKES).remove(KEY_NOTICE)
            if (p.contains(KEY_BLOCKED_BUILD)) {
                edit.remove(KEY_BLOCKED_BUILD).remove(KEY_BLOCKED_SINCE)
                EventLog.add("CarLink", "Wi-Fi Direct stayed up ${lasted / 1000} s; Automatic may use it again")
            }
        }
        edit.apply()
    }

    private fun clearMarker(edit: android.content.SharedPreferences.Editor) =
        edit.remove(KEY_ZYGOTE).remove(KEY_ELAPSED).remove(KEY_BOOT_ID).remove(KEY_BOOT_WALL).remove(KEY_WALL).remove(KEY_CONNECTED)

    /** At the main process's start: did the system die under the last Wi-Fi Direct attempt? */
    fun checkAfterStart(context: Context) = checkAfterStart(context, here(),
        chosenByHand = runCatching {
            com.carlink.core.settings.UnifiedSettingsStore(context).load().connectionMethod == com.carlink.core.settings.ConnectionMethod.WIFI_DIRECT
        }.getOrDefault(false),
        pauseAutomaticStarts = { com.carlink.core.settings.CarLinkPreferences(context).autoConnectPaused = true })

    /**
     * [checkAfterStart] with the process facts given (tests). [chosenByHand]: the connection method is
     * Wi-Fi Direct. [pauseAutomaticStarts] runs when Home's dialog is raised.
     */
    internal fun checkAfterStart(context: Context, now: Marker, chosenByHand: Boolean = false, pauseAutomaticStarts: () -> Unit = {}) {
        val p = prefs(context)
        if (!p.contains(KEY_ELAPSED)) return
        val marker = Marker(p.getInt(KEY_ZYGOTE, -1), p.getLong(KEY_ELAPSED, 0), p.getString(KEY_BOOT_ID, null), p.getLong(KEY_BOOT_WALL, -1),
            p.getLong(KEY_WALL, -1))
        val edit = clearMarker(p.edit())
        val bootCheck = if (marker.bootId != null && now.bootId != null) "boot id read" else "boot id unreadable: uptime fallback"
        val verdict = judge(marker, now)
        val restart = verdict.restart
        if (restart == null) {
            EventLog.add("CarLink", "the last Wi-Fi Direct attempt did not end cleanly, but it is not counted as a system restart: ${verdict.why} ($bootCheck)")
            edit.apply()
            return
        }
        val strikes = strikesAfter(strikeTimes(p), System.currentTimeMillis())
        edit.putString(KEY_STRIKES, strikes.joinToString(","))
        val wasBlocked = p.getString(KEY_BLOCKED_BUILD, null) == Build.FINGERPRINT
        val blocked = wasBlocked || blocksAfter(restart, strikes.size)
        val what = when (restart) {
            Restart.SYSTEM -> "this stereo's system restarted ${(now.elapsedMillis - marker.elapsedMillis) / 1000} s after a Wi-Fi Direct attempt started " +
                "(zygote ${marker.zygotePid} -> ${now.zygotePid}, $bootCheck)"
            Restart.REBOOT -> "this stereo rebooted and was back ${(now.bootWallMillis - marker.wallMillis).coerceAtLeast(0) / 1000} s after a " +
                "Wi-Fi Direct attempt started ($bootCheck, boot reason ${bootReason() ?: "unknown"})"
        }
        when {
            blocked && !wasBlocked -> {
                edit.putString(KEY_BLOCKED_BUILD, Build.FINGERPRINT).putLong(KEY_BLOCKED_SINCE, System.currentTimeMillis())
                EventLog.add("CarLink", "$what (${strikes.size} counted in a day); Automatic skips Wi-Fi Direct on this firmware from now on")
            }
            blocked -> EventLog.add("CarLink", "$what; Automatic already skips Wi-Fi Direct on this firmware")
            else -> EventLog.add("CarLink", "$what (${strikes.size} of $STRIKES); Automatic leaves Wi-Fi Direct alone for ${HOLD_MILLIS / 60_000} min")
        }
        if (raisesNotice(blocked, chosenByHand)) {
            edit.putBoolean(KEY_NOTICE, true)
            // Otherwise the phone's Bluetooth link starts the next attempt, and the next restart, before the dialog can be read.
            runCatching(pauseAutomaticStarts)
            EventLog.add("CarLink", "Wi-Fi Direct restarted this stereo: automatic starts paused for up to " +
                "${com.carlink.core.settings.CarLinkPreferences.PAUSE_MILLIS / 60_000} min, or until the driver connects")
        }
        edit.apply()
        // The stereo just came back from the restart; Home may not be on screen, so say it now as well.
        runCatching {
            android.widget.Toast.makeText(context.applicationContext, com.carlink.core.R.string.carlink_core_wifi_direct_restarted,
                android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** This process's facts, as a marker. */
    private fun here(): Marker {
        val elapsed = SystemClock.elapsedRealtime()
        val wall = System.currentTimeMillis()
        return Marker(zygotePid(), elapsed, bootId(), wall - elapsed, wall)
    }

    /** Why the stereo booted, as its firmware says it (for the log only: units name a power-on and a panic differently). */
    private fun bootReason(): String? = runCatching {
        val get = Class.forName("android.os.SystemProperties").getMethod("get", String::class.java)
        listOf("sys.boot.reason", "ro.boot.bootreason").firstNotNullOfOrNull { (get.invoke(null, it) as? String)?.takeIf(String::isNotBlank) }
    }.getOrNull()

    /** The kernel's id of this boot: new at every real boot, unchanged when only the system restarts. Null when unreadable. */
    private fun bootId(): String? =
        runCatching { java.io.File("/proc/sys/kernel/random/boot_id").readText().trim().takeIf { it.isNotEmpty() } }.getOrNull()

    private fun zygotePid(): Int = runCatching { android.system.Os.getppid() }.getOrDefault(-1)

    private fun prefs(context: Context) = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
