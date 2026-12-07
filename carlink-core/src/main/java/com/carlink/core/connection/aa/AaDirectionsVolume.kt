package com.carlink.core.connection.aa

import android.content.Context
import android.media.AudioManager
import android.util.Log

/**
 * ":aa" process, fork-only: the driver's directions level on the HCN / MT8163 stereo.
 *
 * Android Auto's directions play on the call stream there (DiAuto's guidance channel, ID_AU1), and the
 * stereo puts every stream back to its start-up level (1 of 40) each time it wakes. It ignores
 * setStreamVolume on the call stream but takes volume steps (CAN Probe 1.3 on the stereo, 2026-12-07),
 * so the call stream is stepped to [TARGET] when the session's first picture arrives, which is every
 * power-on. The knob still works afterwards; nothing is forced again until the next session.
 * Only on stereos with HCN's CarInfo, so a tablet's call volume is left alone.
 */
object AaDirectionsVolume {
    private const val TAG = "CarLink-AA-DirVol"
    /** The level the driver asked for (of the stereo's 40). */
    const val TARGET = 22
    private const val CARINFO_PACKAGE = "com.hcn.autocan"

    fun applyIfHcn(context: Context) {
        val isHcn = runCatching { context.packageManager.getPackageInfo(CARINFO_PACKAGE, 0); true }.getOrDefault(false)
        if (!isHcn) return
        val audio = context.getSystemService(AudioManager::class.java) ?: return
        runCatching { step(audio) }.onFailure { Log.w(TAG, "directions level not set: $it") }
    }

    /** Steps the call stream to [TARGET] (or its maximum); internal for tests. Returns the level it ends at. */
    internal fun step(audio: AudioManager): Int {
        val stream = AudioManager.STREAM_VOICE_CALL
        val target = minOf(TARGET, audio.getStreamMaxVolume(stream))
        val before = audio.getStreamVolume(stream)
        var steps = 0
        while (steps < 60) {
            val v = audio.getStreamVolume(stream)
            if (v == target) break
            val direction = if (v < target) AudioManager.ADJUST_RAISE else AudioManager.ADJUST_LOWER
            audio.adjustStreamVolume(stream, direction, 0)
            steps++
            if (audio.getStreamVolume(stream) == v) {
                // A unit that only takes a step it may show: try once with the volume panel, then give up.
                audio.adjustStreamVolume(stream, direction, AudioManager.FLAG_SHOW_UI)
                if (audio.getStreamVolume(stream) == v) break
            }
        }
        val after = audio.getStreamVolume(stream)
        Log.i(TAG, "directions (call stream) $before -> $after of ${audio.getStreamMaxVolume(stream)} in $steps steps, target $target")
        return after
    }
}
