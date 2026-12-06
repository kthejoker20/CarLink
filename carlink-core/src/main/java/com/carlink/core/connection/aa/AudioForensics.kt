package com.carlink.core.connection.aa

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import android.provider.Settings
import com.andrerinas.openheadunit.aap.protocol.Channel
import com.andrerinas.openheadunit.utils.AppLog
import com.carlink.core.detect.SystemProps

/**
 * ":aa" process, while an Android Auto session runs: what the head unit's audio system does around
 * Android Auto's sound, for the shared connection log. All lines start with "AudioForensics:".
 *
 * Built for a stereo (Alps MT8163) where directions on the call stream went silent after a Bluetooth
 * hands-free call until a reboot, and their volume fell back to the stereo's default at each boot. The
 * log answers: did the audio mode stay in a call, was the stream muted or turned down, does the knob
 * change Android's stream volumes or only the stereo's own, did the phone send silence.
 *
 * - A snapshot (mode, SCO, every stream's volume and mute, the stereo's volume properties and
 *   volume-like system settings) at session start, at each prompt's start and end, and every
 *   [POLL_MS] only as the lines that changed.
 * - Every volume, mute, ringer, SCO and hands-free broadcast as it comes.
 * - The players the system reports (usage and state), as they change.
 * - Per prompt: how long it played and its loudest sample (0 means the phone sent silence).
 *
 * Read-only: it never changes a volume or the audio mode.
 *
 * Off unless asked: Diagnostics › "Record sound details" ([ENABLED_KEY]) turns it on
 * for an hour, from the running Android Auto connection or the next one (it ends at the hour, in a session
 * or at the next one's start). It reads the stereo's whole
 * settings table and every stream while a session runs, which is too much for every drive on a weak unit.
 */
object AudioForensics {
    private const val P = "AudioForensics:"

    /** In DiAuto's preferences (`:aa`): true = record Android Auto sessions until [UNTIL_KEY]. */
    const val ENABLED_KEY = "carlink-audio-log"
    /** Wall-clock time the recording ends by itself; set at the first session after the ask. */
    const val UNTIL_KEY = "carlink-audio-log-until"
    /** Long enough for a test drive with restarts in it (a one-session ask died with the app on a stereo that restarted). */
    const val LASTS_MILLIS = 60 * 60 * 1000L

    /**
     * Starts the log when the driver asked for it. The ask holds for [LASTS_MILLIS] from its first
     * session, across sessions and restarts of the app, then clears itself; false when not recording.
     */
    fun startIfAsked(ctx: Context, prefs: android.content.SharedPreferences, now: Long = System.currentTimeMillis()): Boolean {
        if (!prefs.getBoolean(ENABLED_KEY, false)) {
            if (prefs.contains(UNTIL_KEY)) prefs.edit().remove(UNTIL_KEY).apply()
            return false
        }
        val saved = prefs.getLong(UNTIL_KEY, 0L)
        val until = when {
            saved == 0L -> (now + LASTS_MILLIS).also { prefs.edit().putLong(UNTIL_KEY, it).apply() }
            now > saved -> {
                prefs.edit().putBoolean(ENABLED_KEY, false).remove(UNTIL_KEY).apply()
                return false
            }
            // The clock is far behind the end: a stereo whose clock starts in the past after a restart (MT8163),
            // the case the hour across restarts is for. The ask holds: a fresh hour from now.
            saved - now > LASTS_MILLIS -> (now + LASTS_MILLIS).also { prefs.edit().putLong(UNTIL_KEY, it).apply() }
            else -> saved
        }
        AppLog.i("$P recording this session (asked in Diagnostics); it stays on for an hour from the first one")
        asked = prefs
        start(ctx, endsInMillis = until - now)
        return true
    }

    /**
     * Whether the ask still holds, for Diagnostics: on, and its hour not over (an hour that ended between
     * sessions leaves [ENABLED_KEY] on until the next session's start clears it).
     */
    fun recording(enabled: Boolean, until: Long, now: Long = System.currentTimeMillis()) =
        enabled && (until == 0L || now <= until)

    /**
     * The driver switched the ask off: stop now, and forget the hour's end, so that a later ask gets a
     * whole hour of its own (the old end switched a new ask straight off again).
     */
    fun switchedOff(prefs: android.content.SharedPreferences) {
        if (prefs.contains(UNTIL_KEY)) prefs.edit().remove(UNTIL_KEY).apply()
        stop()
    }
    /**
     * 30 s, not 2 s: a poll reads every stream, the stereo's properties and the whole system settings
     * table. Broadcasts and each prompt's start and end already take a snapshot when something happens;
     * the poll only catches a change nothing announced.
     */
    private const val POLL_MS = 30_000L
    private const val PROMPT_IDLE_MS = 1_200L

    private val STREAMS = listOf(
        0 to "VOICE_CALL", 1 to "SYSTEM", 2 to "RING", 3 to "MUSIC", 4 to "ALARM", 5 to "NOTIFICATION",
        6 to "BLUETOOTH_SCO", 8 to "DTMF", 9 to "TTS", 10 to "ACCESSIBILITY",
    )

    /** Stereo properties worth watching: volume, Bluetooth, ZLink's stream choices. */
    private val ALL_PROPS = listOf(
        "sys.audio.percentage", "persist.sys.bt.volumesync", "persist.zj.apm.outputvol",
        "rw.zlink.audiostream.speech", "rw.zlink.audiostream.tts", "rw.zlink.audiostream.phonecall",
        "persist.vendor.audiohal.besloudness_state", "vendor.audiohal.hfp.aec",
    )

    /**
     * The properties that answered when all were last asked. One an app may not read (ZLink's on the
     * MT8163 stereo) costs a libc error and an SELinux denial in the system log at every read, so the
     * polls and prompts ask only these. An unset property reads the same as a forbidden one, and one
     * can get its value later (`vendor.audiohal.hfp.aec`, likely only in a call): all are asked again
     * at each session's start and after each broadcast (few, and mostly around calls).
     */
    @Volatile private var readableProps: List<String>? = null

    private val SETTING_WORDS = listOf("vol", "navi", "gain", "mute", "bt_", "call", "ring", "sound", "audio", "mix")

    @Volatile private var handler: Handler? = null
    @Volatile private var app: Context? = null
    @Volatile private var running = false
    private var last: Map<String, String> = emptyMap()
    private var lastPlayers: String? = null
    private var receiver: BroadcastReceiver? = null
    private var playbackCallback: Any? = null
    /** The preferences the ask lives in, for [expire]. */
    @Volatile private var asked: android.content.SharedPreferences? = null

    /** The hour is over during a session: the ask clears itself here too, not only at the next session's start. */
    private val expire = Runnable {
        if (!running) return@Runnable
        AppLog.i("$P the hour is over; recording stops")
        asked?.edit()?.putBoolean(ENABLED_KEY, false)?.remove(UNTIL_KEY)?.apply()
        stop()
    }

    // Prompt tracking, written from the engine's audio threads.
    private class Prompt(var startedAt: Long = 0L, var lastWriteAt: Long = 0L, var peak: Int = 0, var bytes: Long = 0L)
    private val prompts = mutableMapOf<Int, Prompt>()
    /** Handler tokens per channel (Handler matches tokens by identity). */
    private val tokens = mapOf(Channel.ID_AU1 to Any(), Channel.ID_AU2 to Any())

    private val poll = object : Runnable {
        override fun run() {
            if (!running) return
            diff("poll")
            players()
            handler?.postDelayed(this, POLL_MS)
        }
    }

    private fun thread(): Handler = handler ?: synchronized(this) {
        handler ?: Handler(HandlerThread("carlink-audio-forensics").apply { start() }.looper).also { handler = it }
    }

    /** The session's transport started: full snapshot, then watch, for [endsInMillis] at most. */
    fun start(context: Context, endsInMillis: Long = LASTS_MILLIS) {
        val ctx = context.applicationContext
        app = ctx
        val h = thread()
        h.post {
            h.removeCallbacks(expire)
            h.postDelayed(expire, endsInMillis)
            if (running) return@post
            running = true
            AppLog.i("$P session start ${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT}")
            last = snapshot(ctx, allProps = true)
            last.forEach { (k, v) -> AppLog.i("$P  $k=$v") }
            devices(ctx)
            register(ctx)
            players()
            handler?.postDelayed(poll, POLL_MS)
        }
    }

    /** The session ended: one last diff, then stop watching. */
    fun stop() {
        val h = handler ?: return
        h.post {
            if (!running) return@post
            diff("session end")
            running = false
            h.removeCallbacks(poll)
            h.removeCallbacks(expire)
            unregister()
            synchronized(prompts) { prompts.clear() }
            AppLog.i("$P session end")
        }
    }

    /**
     * Each played buffer (engine audio thread; keep it cheap): the first one after a quiet gap starts a
     * prompt, and [PROMPT_IDLE_MS] without one ends it.
     */
    fun onPcm(channel: Int, data: ByteArray, length: Int) {
        if (!running || channel == Channel.ID_AUD) return
        val now = SystemClock.elapsedRealtime()
        var peak = 0
        var i = 0
        while (i + 1 < length) {
            val s = (data[i].toInt() and 0xff) or (data[i + 1].toInt() shl 8)
            val a = if (s < 0) -s else s
            if (a > peak) peak = a
            i += 2
        }
        val started: Boolean
        synchronized(prompts) {
            val p = prompts.getOrPut(channel) { Prompt() }
            started = p.startedAt == 0L
            if (started) { p.startedAt = now; p.peak = 0; p.bytes = 0 }
            p.lastWriteAt = now
            if (peak > p.peak) p.peak = peak
            p.bytes += length
        }
        val h = handler ?: return
        if (started) h.post { diff("${Channel.name(channel)} prompt start") }
        val token = tokens[channel] ?: return
        h.removeCallbacksAndMessages(token)
        h.postAtTime({ endPrompt(channel) }, token, SystemClock.uptimeMillis() + PROMPT_IDLE_MS)
    }

    private fun endPrompt(channel: Int) {
        val p = synchronized(prompts) { prompts.remove(channel) } ?: return
        val ms = p.lastWriteAt - p.startedAt
        AppLog.i("$P ${Channel.name(channel)} prompt end: ${ms}ms, ${p.bytes} bytes, peak ${p.peak}/32767" +
            if (p.peak == 0) " (the phone sent silence)" else "")
        diff("${Channel.name(channel)} prompt end")
    }

    /** Everything watched, as stable `key=value` pairs. */
    private fun snapshot(ctx: Context, allProps: Boolean = false): Map<String, String> {
        val out = linkedMapOf<String, String>()
        val am = ctx.getSystemService(AudioManager::class.java) ?: return out
        out["mode"] = modeName(am.mode)
        out["ringer"] = runCatching { am.ringerMode.toString() }.getOrDefault("?")
        @Suppress("DEPRECATION")
        out["sco"] = runCatching { "on=${am.isBluetoothScoOn} a2dp=${am.isBluetoothA2dpOn} speaker=${am.isSpeakerphoneOn} mic_mute=${am.isMicrophoneMute}" }.getOrDefault("?")
        out["active"] = runCatching { "music=${am.isMusicActive}" }.getOrDefault("?")
        STREAMS.forEach { (stream, name) ->
            out["stream.$name"] = runCatching {
                val mute = if (Build.VERSION.SDK_INT >= 23) am.isStreamMute(stream) else false
                "${am.getStreamVolume(stream)}/${am.getStreamMaxVolume(stream)}" + if (mute) " MUTED" else ""
            }.getOrElse { "? (${it.javaClass.simpleName})" }
        }
        val answered = ArrayList<String>()
        val all = allProps || readableProps == null
        (if (all) ALL_PROPS else readableProps.orEmpty()).forEach { key ->
            SystemProps.get(key)?.takeIf { it.isNotEmpty() }?.let { out["prop.$key"] = it; answered += key }
        }
        if (all) readableProps = answered
        systemSettings(ctx).forEach { (k, v) -> out["setting.$k"] = v }
        return out
    }

    /** Settings.System rows whose names look like volume or routing (the stereo keeps its sliders there, if anywhere). */
    private fun systemSettings(ctx: Context): Map<String, String> = runCatching {
        val rows = sortedMapOf<String, String>()
        ctx.contentResolver.query(Settings.System.CONTENT_URI, arrayOf("name", "value"), null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val name = c.getString(0) ?: continue
                if (SETTING_WORDS.any { name.contains(it, ignoreCase = true) } && !personal(name)) rows[name] = c.getString(1) ?: "null"
            }
        }
        rows as Map<String, String>
    }.getOrElse { mapOf("unreadable" to (it.javaClass.simpleName)) }

    /** A volume broadcast for a stream that only follows another one's volume ([alias]); the alias's own line says it. */
    internal fun mirroredVolume(stream: Int, alias: Int) = stream >= 0 && alias >= 0 && stream != alias

    private fun diff(reason: String, allProps: Boolean = false) {
        val ctx = app ?: return
        val now = snapshot(ctx, allProps)
        val changed = now.filter { (k, v) -> last[k] != v }.map { (k, v) -> "$k ${last[k] ?: "-"}→$v" } +
            last.keys.filter { it !in now }.map { "$it ${last[it]}→gone" }
        last = now
        if (changed.isNotEmpty() || reason != "poll") {
            AppLog.i("$P $reason: mode=${now["mode"]} call=${now["stream.VOICE_CALL"]} notif=${now["stream.NOTIFICATION"]} " +
                "music=${now["stream.MUSIC"]} sco=${now["sco"]}" + if (changed.isEmpty()) "" else " | changed: ${changed.joinToString("; ")}")
        }
    }

    private fun devices(ctx: Context) {
        val am = ctx.getSystemService(AudioManager::class.java) ?: return
        runCatching {
            // The type only: a Bluetooth output's name is the remote device's (a phone's) name.
            val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString { "${it.type}" }
            AppLog.i("$P outputs: $outs")
        }
    }

    private fun players() {
        if (Build.VERSION.SDK_INT < 26) return
        val am = app?.getSystemService(AudioManager::class.java) ?: return
        val list = runCatching { am.activePlaybackConfigurations.map(::player).sorted().joinToString(", ") }.getOrNull() ?: return
        if (list != lastPlayers) {
            lastPlayers = list
            AppLog.i("$P players: ${list.ifEmpty { "none" }}")
        }
    }

    private fun player(c: AudioPlaybackConfiguration): String {
        val a = c.audioAttributes
        // toString carries the state and uid on most builds; keep it short.
        val state = Regex("state:(\\w+)").find(c.toString())?.groupValues?.get(1) ?: "?"
        return "usage=${a.usage}/content=${a.contentType}/$state"
    }

    private fun register(ctx: Context) {
        val r = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val e = intent.extras
                @Suppress("DEPRECATION")
                val detail = e?.keySet()?.sorted()?.filterNot(::carriesNumber)
                    ?.joinToString(" ") { "${it.substringAfterLast('.')}=${e.get(it)}" }.orEmpty()
                // One knob step arrives once per stream sharing the volume (nine lines on the MT8163 stereo).
                if (intent.action == VOLUME_CHANGED && mirroredVolume(
                        intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE", -1),
                        intent.getIntExtra("android.media.EXTRA_VOLUME_STREAM_TYPE_ALIAS", -1))) return
                AppLog.i("$P broadcast ${intent.action?.substringAfterLast('.')} ${maskNumbers(detail)}")
                if (intent.action != VOLUME_CHANGED && running) diff("after ${intent.action?.substringAfterLast('.')}", allProps = true)
            }
        }
        val filter = IntentFilter().apply {
            listOf(
                VOLUME_CHANGED, "android.media.STREAM_MUTE_CHANGED_ACTION", "android.media.MASTER_MUTE_CHANGED_ACTION",
                AudioManager.RINGER_MODE_CHANGED_ACTION, AudioManager.ACTION_SCO_AUDIO_STATE_UPDATED,
                AudioManager.ACTION_AUDIO_BECOMING_NOISY,
                "android.bluetooth.headset.profile.action.AUDIO_STATE_CHANGED",
                "android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED",
                "android.bluetooth.headsetclient.profile.action.AUDIO_STATE_CHANGED",
                "android.bluetooth.headsetclient.profile.action.AG_CALL_CHANGED",
                "android.intent.action.PHONE_STATE",
            ).forEach(::addAction)
        }
        // On this object's own thread, like every other snapshot: a snapshot reads the whole settings table
        // (too slow for ":aa"'s main thread, which draws the projection), and `last` has no lock.
        runCatching {
            if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(r, filter, null, handler, Context.RECEIVER_EXPORTED)
            else ctx.registerReceiver(r, filter, null, handler)
            receiver = r
        }.onFailure { AppLog.w("$P broadcasts not watched: ${it.message}") }
        if (Build.VERSION.SDK_INT >= 26) runCatching {
            val cb = object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>?) { players() }
            }
            ctx.getSystemService(AudioManager::class.java)?.registerAudioPlaybackCallback(cb, handler)
            playbackCallback = cb
        }
    }

    private fun unregister() {
        val ctx = app ?: return
        receiver?.let { runCatching { ctx.unregisterReceiver(it) } }
        receiver = null
        if (Build.VERSION.SDK_INT >= 26) (playbackCallback as? AudioManager.AudioPlaybackCallback)?.let {
            runCatching { ctx.getSystemService(AudioManager::class.java)?.unregisterAudioPlaybackCallback(it) }
        }
        playbackCallback = null
        lastPlayers = null
    }

    private const val VOLUME_CHANGED = "android.media.VOLUME_CHANGED_ACTION"

    /**
     * A broadcast extra that can carry a phone number (PHONE_STATE's `incoming_number` on Android 7 to 9 with
     * the phone permission, which DiAuto has; a hands-free call's number): never in the log.
     */
    internal fun carriesNumber(key: String) = key.contains("number", ignoreCase = true)

    /** A settings row that can hold a phone number, a device name or an address (`bt_last_call_number`, `bt_phone_name`). */
    internal fun personal(name: String) = carriesNumber(name) || PERSONAL_WORDS.any { name.contains(it, ignoreCase = true) }
    private val PERSONAL_WORDS = listOf("name", "addr", "mac", "contact", "imei", "serial")

    /** A hands-free call's text carries the phone number: never in the log. */
    internal fun maskNumbers(text: String): String = text.replace(Regex("mNumber: [^,}]*"), "mNumber: [masked]")

    internal fun modeName(mode: Int): String = when (mode) {
        AudioManager.MODE_NORMAL -> "NORMAL"
        AudioManager.MODE_RINGTONE -> "RINGTONE"
        AudioManager.MODE_IN_CALL -> "IN_CALL"
        AudioManager.MODE_IN_COMMUNICATION -> "IN_COMMUNICATION"
        else -> "MODE_$mode"
    }
}
