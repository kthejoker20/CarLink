package com.carlink.core.connection.aa

import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.KeyEvent
import com.andrerinas.openheadunit.App
import com.andrerinas.openheadunit.HostIntegration
import com.andrerinas.openheadunit.connection.CommManager.ConnectionState
import java.io.File
import java.util.concurrent.Executors

/**
 * Fork: what the phone plays through Android Auto (Spotify, iHeartRadio, …), for the floating button.
 *
 * In ":aa", the phone's media metadata and playback status (sent by the phone to every head unit) go
 * to the main process as one explicit package broadcast, [ACTION_PHONE_MEDIA], each time they change;
 * the cover goes through a file in the app's cache, since it can be too large for a broadcast. The
 * other way, [pressKey] sends back / play-pause / next to the phone as Android Auto media keys.
 */
object AaPhoneMedia {
    private const val TAG = "CarLink-AA2"

    /** ":aa" → main: the phone's song, source app and play state; [EXTRA_ACTIVE] false when the session ended. */
    const val ACTION_PHONE_MEDIA = "com.carlink.app.action.AA2_PHONE_MEDIA"
    const val EXTRA_ACTIVE = "active"
    const val EXTRA_SONG = "song"
    const val EXTRA_ARTIST = "artist"
    const val EXTRA_ALBUM = "album"
    const val EXTRA_SOURCE = "source"
    const val EXTRA_PLAYING = "playing"
    /** Goes up each time the cover changes; 0 = no cover. The image is [artFile]. */
    const val EXTRA_ART_SEQ = "art_seq"

    /** main → ":aa": a media key for the phone ([EXTRA_KEY_CODE]: KEYCODE_MEDIA_PREVIOUS, _PLAY_PAUSE or _NEXT). */
    internal const val COMMAND_MEDIA_KEY = "media_key"
    private const val EXTRA_KEY_CODE = "key_code"
    private val KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_NEXT)

    private val worker = Executors.newSingleThreadExecutor { Thread(it, "carlink-aa2-media").apply { isDaemon = true } }

    fun artFile(context: Context): File = File(context.applicationContext.cacheDir, "aa_phone_art.img")

    // ---- main process ----

    /** Sends [keyCode] to the phone in the running Android Auto session; ignored when there is none. */
    fun pressKey(context: Context, keyCode: Int) {
        if (keyCode !in KEYS) return
        context.sendBroadcast(Intent(AaProtocol.ACTION_COMMAND).setClass(context, AaCommandReceiver::class.java)
            .putExtra(AaProtocol.EXTRA_COMMAND, COMMAND_MEDIA_KEY)
            .putExtra(EXTRA_KEY_CODE, keyCode))
    }

    // ---- ":aa" process ----

    private var song = ""
    private var artist = ""
    private var album = ""
    private var source = ""
    private var playing = false
    private var artSeq = 0
    private var artHash = 0
    private var sent: List<Any>? = null

    /** Called from [AaEngineHooks.install]: follows the engine's hooks from now on. */
    internal fun install(app: Context) {
        HostIntegration.onPhoneSong = { s, a, al, art -> worker.execute { onSong(app, s, a, al, art) } }
        HostIntegration.onPhoneMediaSource = { src -> worker.execute { if (src.trim() != source) { source = src.trim(); send(app) } } }
    }

    /** The phone's play state (chained from [HostIntegration.onPhonePlaying]). */
    internal fun onPlaying(app: Context, now: Boolean) = worker.execute {
        if (now != playing) { playing = now; send(app) }
    }

    /** The session ended: the button forgets the phone's song. */
    internal fun sessionEnded(app: Context) = worker.execute {
        val had = sent != null
        song = ""; artist = ""; album = ""; source = ""; playing = false; artHash = 0; sent = null
        if (had) app.sendBroadcast(Intent(ACTION_PHONE_MEDIA).setPackage(app.packageName).putExtra(EXTRA_ACTIVE, false))
    }

    /** [COMMAND_MEDIA_KEY], off the main thread and off the command queue (a USB start blocks it for seconds). */
    internal fun onKey(app: Context, intent: Intent) {
        val code = intent.getIntExtra(EXTRA_KEY_CODE, 0)
        if (code !in KEYS) return
        worker.execute {
            val comm = App.provide(app).commManager
            if (comm.connectionState.value !is ConnectionState.TransportStarted) return@execute
            Log.i(TAG, "phone media key ${KeyEvent.keyCodeToString(code)} from the floating button")
            comm.send(code, true)
            comm.send(code, false)
        }
    }

    private fun onSong(app: Context, s: String, a: String, al: String, art: ByteArray?) {
        song = s.trim(); artist = a.trim(); album = al.trim()
        val hash = art?.contentHashCode() ?: 0
        if (hash != artHash) {
            artHash = hash
            artSeq = if (art == null) 0 else nextSeq()
            if (art != null) runCatching {
                val file = artFile(app)
                val tmp = File(file.parentFile, file.name + ".tmp")
                tmp.writeBytes(art)
                if (!tmp.renameTo(file)) { file.delete(); tmp.renameTo(file) }
            }.onFailure { Log.w(TAG, "phone cover not saved: ${it.message}"); artSeq = 0 }
        }
        send(app)
    }

    private var seqCounter = 0
    private fun nextSeq(): Int { seqCounter = if (seqCounter == Int.MAX_VALUE) 1 else seqCounter + 1; return seqCounter }

    private fun send(app: Context) {
        val now = listOf(song, artist, album, source, playing, artSeq)
        if (now == sent) return
        sent = now
        app.sendBroadcast(Intent(ACTION_PHONE_MEDIA).setPackage(app.packageName)
            .putExtra(EXTRA_ACTIVE, true)
            .putExtra(EXTRA_SONG, song).putExtra(EXTRA_ARTIST, artist).putExtra(EXTRA_ALBUM, album)
            .putExtra(EXTRA_SOURCE, source).putExtra(EXTRA_PLAYING, playing).putExtra(EXTRA_ART_SEQ, artSeq))
    }
}
