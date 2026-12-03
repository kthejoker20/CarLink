package com.carlink.core.connection.aa

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.SharedPreferences
import android.media.AudioManager
import android.os.Build
import android.os.SystemClock
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.utils.AppLog

/**
 * ":aa" process, while an Android Auto session runs: keeps spoken directions audible on a stereo whose
 * phone module leaves Android in call mode, and keeps their volume across the stereo's reboots.
 *
 * Seen on an Alps MT8163 stereo (AudioForensics, 2026-12-02) with "Separate audio streams" on, where
 * directions play on the call stream:
 * - After a Bluetooth hands-free call ended and its audio link closed, the audio mode stayed IN_CALL.
 *   The call stream then went to the closed call path, so directions were silent (the phone's audio
 *   was there, peak 14554) until a reboot; the knob turned the call volume, and the radio played loud.
 * - At each boot the stereo sets every stream to its `default_audio_volume` (5 of 40), so the
 *   directions' level set with the knob was lost.
 *
 * So: once a call has ended and its audio closed for [SETTLE_MS], a mode still in a call is set back to
 * NORMAL; if the mode does not move, each prompt plays on the music stream instead of the dead call path
 * until it does. The call stream's level the driver last set outside a call is restored at the next
 * session. A call in progress is never touched: nothing happens until a call is seen to end.
 */
object CallModeGuard {
    private const val P = "CallModeGuard:"
    private const val SETTLE_MS = 2_000L
    private const val PREFS = "carlink_call_mode_guard"
    private const val KEY_VOLUME = "call_stream_volume"

    @Volatile private var app: Context? = null
    @Volatile private var running = false
    private var receiver: BroadcastReceiver? = null

    /** Calls by id that are in a live state (not TERMINATED). */
    private val liveCalls = mutableSetOf<String>()
    /** When the hands-free audio link last closed (elapsedRealtime), or 0 while it is open / unseen. */
    @Volatile private var audioClosedAt = 0L
    @Volatile private var callEnded = false
    @Volatile private var loggedFallback = false

    /** Directions play on the call stream: "Separate audio streams" without car volume groups. */
    private fun directionsOnCallStream(ctx: Context): Boolean {
        val p = ctx.getSharedPreferences(com.andrerinas.openheadunit.utils.Settings.PREFS_NAME, Context.MODE_PRIVATE)
        return p.getBoolean("separate-audio-streams", false) && !p.getBoolean("car-volume-groups", false)
    }

    fun start(context: Context) {
        val ctx = context.applicationContext
        app = ctx
        if (running) return
        running = true
        synchronized(liveCalls) { liveCalls.clear() }
        audioClosedAt = 0L
        callEnded = false
        loggedFallback = false
        if (directionsOnCallStream(ctx)) restoreVolume(ctx)
        register(ctx)
    }

    fun stop() {
        if (!running) return
        running = false
        val ctx = app ?: return
        receiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        receiver = null
    }

    /**
     * [com.andrerinas.openheadunit.HostIntegration.trackStream]: a speech track on the call stream while the
     * mode is stuck in a call after one ended. First tries to set the mode back; if it stays, music.
     */
    fun trackStream(channel: Int, stream: Int): Int? {
        if (!running || channel != Channel.ID_AU1 || stream != AudioManager.STREAM_VOICE_CALL) return null
        val ctx = app ?: return null
        val am = ctx.getSystemService(AudioManager::class.java) ?: return null
        if (!stuck(am)) return null
        resetMode(am, "a prompt is starting")
        if (am.mode == AudioManager.MODE_NORMAL) return null
        if (!loggedFallback) {
            loggedFallback = true
            AppLog.w("$P the mode stays ${AudioForensics.modeName(am.mode)}: directions play on the music stream until it is NORMAL again")
        }
        return AudioManager.STREAM_MUSIC
    }

    /** In a call mode, though a call ended, none is live and the hands-free audio has been closed a while. */
    private fun stuck(am: AudioManager): Boolean {
        val mode = am.mode
        if (mode != AudioManager.MODE_IN_CALL && mode != AudioManager.MODE_IN_COMMUNICATION) return false
        val live = synchronized(liveCalls) { liveCalls.isNotEmpty() }
        return stuckAfterCall(callEnded, live, audioClosedAt, SystemClock.elapsedRealtime())
    }

    /** Pure rule, for tests: a call was seen to end, none is live, its audio closed [SETTLE_MS] ago or more. */
    internal fun stuckAfterCall(callEnded: Boolean, liveCall: Boolean, audioClosedAt: Long, now: Long): Boolean =
        callEnded && !liveCall && audioClosedAt > 0L && now - audioClosedAt >= SETTLE_MS

    private fun resetMode(am: AudioManager, why: String) {
        val before = am.mode
        runCatching { am.mode = AudioManager.MODE_NORMAL }
            .onFailure { AppLog.w("$P setMode(NORMAL) failed: ${it.javaClass.simpleName}: ${it.message}") }
        AppLog.i("$P call over, mode was ${AudioForensics.modeName(before)} ($why): set NORMAL -> now ${AudioForensics.modeName(am.mode)}")
    }

    private fun check() {
        val ctx = app ?: return
        if (!running || !directionsOnCallStream(ctx)) return
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        if (stuck(am)) resetMode(am, "after the call ended")
    }

    private fun prefs(ctx: Context): SharedPreferences = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The call stream's level the driver set for directions, back after the stereo's boot reset. */
    private fun restoreVolume(ctx: Context) {
        val saved = prefs(ctx).getInt(KEY_VOLUME, -1)
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        if (saved <= 0 || am.mode != AudioManager.MODE_NORMAL) return
        val now = am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)
        if (now == saved) return
        runCatching { am.setStreamVolume(AudioManager.STREAM_VOICE_CALL, saved, 0) }
            .onFailure { AppLog.w("$P could not restore the directions level: ${it.message}") }
        AppLog.i("$P directions level (call stream) $now -> $saved, as last set; now ${am.getStreamVolume(AudioManager.STREAM_VOICE_CALL)}")
    }

    /** The call state from a hands-free AG_CALL_CHANGED extra's text (the class is hidden): id and state. */
    internal fun parseCall(text: String): Pair<String, String>? {
        val id = Regex("mId: (\\d+)").find(text)?.groupValues?.get(1) ?: return null
        val state = Regex("mState: (\\w+)").find(text)?.groupValues?.get(1) ?: return null
        return id to state
    }

    private fun register(ctx: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    AG_CALL_CHANGED -> {
                        @Suppress("DEPRECATION")
                        val call = intent.extras?.get(EXTRA_CALL)?.toString() ?: return
                        val (id, state) = parseCall(call) ?: return
                        synchronized(liveCalls) {
                            if (state == "TERMINATED") { liveCalls.remove(id); callEnded = true } else liveCalls.add(id)
                        }
                    }
                    HF_AUDIO_STATE_CHANGED -> {
                        // 0 disconnected, 1 connecting, 2 connected.
                        val state = intent.getIntExtra(EXTRA_STATE, -1)
                        audioClosedAt = if (state == 0) SystemClock.elapsedRealtime() else 0L
                        if (state == 0) handler.postDelayed(::check, SETTLE_MS + 200)
                    }
                    VOLUME_CHANGED -> {
                        val stream = intent.getIntExtra(EXTRA_VOLUME_STREAM_TYPE, -1)
                        val value = intent.getIntExtra(EXTRA_VOLUME_STREAM_VALUE, -1)
                        val am = context.getSystemService(AudioManager::class.java)
                        // Outside a call the call stream moves only for directions (the knob during a prompt).
                        if (stream == AudioManager.STREAM_VOICE_CALL && value > 0 && am?.mode == AudioManager.MODE_NORMAL &&
                            directionsOnCallStream(context)) prefs(context).edit().putInt(KEY_VOLUME, value).apply()
                    }
                }
            }
        }
        val filter = IntentFilter().apply { addAction(AG_CALL_CHANGED); addAction(HF_AUDIO_STATE_CHANGED); addAction(VOLUME_CHANGED) }
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(r, filter)
            receiver = r
        }.onFailure { AppLog.w("$P call broadcasts not watched: ${it.message}") }
    }

    private val handler by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }

    private const val AG_CALL_CHANGED = "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED"
    private const val EXTRA_CALL = "android.bluetooth.headsetclient.extra.CALL"
    private const val HF_AUDIO_STATE_CHANGED = "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED"
    private const val EXTRA_STATE = "android.bluetooth.profile.extra.STATE"
    private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"
    private const val EXTRA_VOLUME_STREAM_TYPE = "android.media.EXTRA_VOLUME_STREAM_TYPE"
    private const val EXTRA_VOLUME_STREAM_VALUE = "android.media.EXTRA_VOLUME_STREAM_VALUE"
}
