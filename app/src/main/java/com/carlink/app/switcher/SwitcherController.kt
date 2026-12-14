package com.carlink.app.switcher

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.hardware.display.DisplayManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.DisplayMetrics
import android.util.Log
import android.view.ContextThemeWrapper
import android.view.Display
import android.view.KeyEvent
import android.view.WindowInsets
import android.view.WindowManager
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.carlink.app.R
import com.carlink.app.ui.HomeActivity
import com.carlink.app.ui.UiPreferences
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.carlink.app.ui.switcher.NowPlaying
import com.carlink.app.ui.switcher.RecentSong
import com.carlink.app.ui.switcher.SwitchPromptCard
import com.carlink.app.ui.switcher.SwitcherActions
import com.carlink.app.ui.switcher.SwitcherButton
import com.carlink.app.ui.switcher.SwitcherBar
import com.carlink.app.ui.switcher.RadioPreset
import com.carlink.app.ui.switcher.barTemperature
import com.carlink.app.ui.switcher.buttonTemperature
import com.carlink.app.ui.switcher.SwitcherOverlay
import com.carlink.app.ui.switcher.WeatherOverlay
import com.carlink.app.ui.switcher.RadarLoop
import com.carlink.app.ui.switcher.SwitcherPage
import com.carlink.app.ui.switcher.SwitcherStatus
import com.carlink.app.ui.switcher.SwitcherUi
import com.carlink.app.ui.switcher.switchCandidates
import com.carlink.app.ui.switcher.switcherContent
import com.carlink.app.ui.theme.CarLinkTheme
import com.carlink.app.ui.theme.UiProfile
import com.carlink.app.ui.theme.UiProfileDetector
import com.carlink.core.connection.CarPlaySettingsPolicy
import com.carlink.core.connection.Connection
import com.carlink.core.connection.SessionRequest
import com.carlink.core.connection.SessionState
import com.carlink.core.connection.aa.AaLiveSize
import com.carlink.core.connection.aa.AaPhoneMedia
import com.carlink.core.connection.aa.AaSessionSettings
import com.carlink.core.connection.toLinkState
import com.carlink.core.core.Engine
import com.carlink.core.detect.PairedPhone
import com.carlink.core.detect.PhonesRepository
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.UnifiedSettingsStore
import com.carlink.core.settings.WheelAction
import com.carlink.core.settings.WheelKeyBroadcasts
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.CarPlayHostIntegration
import androidx.compose.ui.res.stringResource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import kotlin.math.min

/**
 * The floating switcher (main process, main thread): a movable round button over the projection,
 * the panel it opens (Home's own parts, ui/switcher) and the "Switch to …?" prompt. All are
 * TYPE_APPLICATION_OVERLAY windows owned by this process.
 *
 * Why the main process owns them, also over Android Auto (whose activity runs in ":aa"): the
 * session ([Connection]), the paired phones ([PhonesRepository]) and CarLink's settings all live
 * here, and an overlay window belongs to the app, not to an activity, so it can float over any
 * process's activity. ":aa" only reports when its projection is resumed and when the driver
 * pressed the learned "CarLink controls" button ([ProjectionVisibility]).
 *
 * Why the panel is an overlay window too, not a transparent activity: starting an activity would
 * pause the projection activity underneath (CarPlay's host and DiAuto react to pause), take the
 * driver out of the projection's task, and need its own task/affinity handling. The panel has no
 * text field, so it needs no keyboard; a focusable overlay receives Back and the wheel, and its
 * transparent full-screen window catches taps outside the card without dimming the picture.
 */
object SwitcherController {
    private const val TAG = "CarLink-Switcher"
    /** Fork: the radio app the panel's Radio tile opens (OpenRadioFM). */
    private const val RADIO_PACKAGE = "com.example.openradiofm"

    /**
     * Fork: the car's outside temperature on HCN stereos. Their CarInfo app (com.hcn.autocan) broadcasts it as
     * text in the stereo's unit (like "41℉") each time the CAN box sends a new reading, and "" when it starts;
     * nothing can ask for the current one, so the last reading is kept in prefs.
     */
    private const val ACTION_OUTSIDE_TEMP = "hcn.air.outdoor_temp"
    private const val EXTRA_OUTSIDE_TEMP = "hcn.air.extra.outdoor_temp"
    private const val PREFS_FORK = "carlink_fork_extras"
    private const val KEY_OUTSIDE_TEMP = "outside_temp"

    /**
     * Fork: OpenRadioFM broadcasts what it is playing so the floating panel can show and drive it
     * while CarPlay / Android Auto projects. The cover is a Deezer image URL; nothing here is ever
     * sent to the phone. Controls go back the other way as [ACTION_REMOTE_CONTROL].
     */
    private const val ACTION_NOW_PLAYING = "com.example.openradiofm.NOW_PLAYING"
    private const val ACTION_REMOTE_CONTROL = "com.example.openradiofm.REMOTE_CONTROL"
    private const val PREFS = "carlink_switcher"
    /** Fork: the last station's logo from OpenRadioFM, shown at once after a restart. */
    private const val LAST_LOGO_FILE = "switcher_last_station_logo.png"
    /** Fork: how soon a radio cover whose download failed is tried again. */
    private const val COVER_RETRY_MS = 10_000L
    private const val IDLE_FADE_MS = 4_000L
    /** Fork: left alone, the button fades to 90 % solid (the driver tried 80 %: too see-through). */
    private const val IDLE_ALPHA = 0.9f

    private lateinit var app: Application
    private val main = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var installed = false
    private var observingSession: Job? = null

    private var session: SessionState = SessionState.Idle
    private var front = FrontState()
    /** The request that had its picture; a later phase of the same request is a reconnect. */
    private var connectedRequest: SessionRequest? = null

    private var button: ButtonWindow? = null
    private var panel: PanelWindow? = null
    private var phones: PhonesRepository? = null
    private var phonesJob: Job? = null
    private var allPhones: List<PairedPhone> = emptyList()
    private var panelUi by mutableStateOf<SwitcherUi?>(null)
    /** What the button shows: the running phone, its dot, and the ring while its panel is open. */
    private var buttonLook by mutableStateOf(ButtonLook(null, SwitcherStatus.OK, false))
    /** Where the panel's card opens (the button's spot, or where it would rest) and the screen it opens on. */
    private var anchor by mutableStateOf(Spot(0, 0))
    private var screenGeometry by mutableStateOf<ButtonGeometry?>(null)

    /** The session's "Switch to …?" offer (a second phone plugged in), and its prompt window. */
    private var pending: SessionRequest? = null
    private var prompt: PanelWindow? = null
    private var promptRequest by mutableStateOf<SessionRequest?>(null)
    private var promptDeadline = 0L
    private val autoDecline = Runnable {
        Log.i(TAG, "switch prompt unanswered; declining")
        Connection.get(app).declineSwitch()
    }

    private val windowContext: Context by lazy { createWindowContext() }
    private val windowManager: WindowManager by lazy { windowContext.getSystemService(WindowManager::class.java) }
    private val preferences by lazy { UiPreferences(app) }

    private val fade = Runnable { button?.animate()?.alpha(IDLE_ALPHA)?.setDuration(350)?.start() }
    private val panelIdle = Runnable {
        Log.i(TAG, "panel idle; closing")
        closePanel()
    }

    private data class ButtonLook(val engine: Engine?, val status: SwitcherStatus, val active: Boolean)

    /** Main process, from Application.onCreate. */
    fun install(application: Application) {
        if (installed) return
        installed = true
        app = application
        ProjectionVisibility.installInMainProcess(application)
        scope.launch {
            ProjectionVisibility.front.collect { state ->
                front = state
                // Any CarLink or projection activity means a session can exist; only then is the
                // session layer touched (creating it early would change its start-up behaviour).
                if (state.projections.isNotEmpty() || state.carLinkScreenInFront) observeSession()
                evaluate()
            }
        }
        // The learned "CarLink controls" wheel button: CarPlay's screen hands it over here, Android Auto's from ":aa".
        // A press the stereo also broadcast (handed to CarPlay by WheelKeyBroadcasts) acts once.
        CarPlayHostIntegration.hostKey = { event -> WheelKeyBroadcasts.duplicateOnCarPlay(event) || hostKey(event) }
        WheelKeyBroadcasts.installForCarPlay(application) { it is CarPlayHostActivity }
        ContextCompat.registerReceiver(application, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) = onWheelKey()
        }, IntentFilter(ProjectionVisibility.ACTION_CONTROLS_KEY), ContextCompat.RECEIVER_NOT_EXPORTED)
        listenForOutsideTemp(application)
        listenForNowPlaying(application)
        startWeatherRefresh()
        startRadarPreload()
        application.registerComponentCallbacks(object : ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: Configuration) {
                // Window metrics follow the rotation a moment later than the callback.
                main.post { relayout() }
            }
            @Deprecated("Deprecated in Java") override fun onLowMemory() = Unit
        })
    }

    /** The driver changed the setting (Settings › General). */
    fun onSettingChanged() {
        if (installed) evaluate()
    }

    private fun observeSession() {
        if (observingSession != null) return
        val connection = Connection.get(app)
        scope.launch {
            connection.pendingSwitch.collect { request ->
                pending = request
                evaluate()
            }
        }
        observingSession = scope.launch {
            connection.state.collect { state ->
                session = state
                trackConnected(state)
                ProjectionVisibility.forgetDeadEngineProcess(app)
                evaluate()
            }
        }
    }

    /** A size was saved that the running session could not take live; it waits for the driver's reconnect. */
    private var sizePending = false

    private fun trackConnected(state: SessionState) {
        val active = state as? SessionState.Active
        // Any reconnect starts with the saved size, so nothing is waiting any more.
        if (active?.phase != SessionState.Phase.Connected) sizePending = false
        when {
            active?.phase == SessionState.Phase.Connected -> connectedRequest = active.request
            state !is SessionState.Failed && active?.request != connectedRequest -> connectedRequest = null
        }
    }

    /** The last show decision and its inputs, logged on change so a hidden button can be explained. */
    private var lastDecision: String? = null
    private var lastLoggedShow = false

    private fun canDrawOverlays() = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(app)

    private fun panelMayShow() =
        SwitcherRules.panelMayShow(session, front.projections, front.carLinkScreenInFront, canDrawOverlays())

    private fun evaluate() {
        val request = pending
        if (request != null && SwitcherRules.shouldShowSwitchPrompt(request, canDrawOverlays())) showPrompt(request)
        else removePrompt()
        // The prompt is the one question on screen: the panel steps aside while it asks.
        if (panel != null && (prompt != null || !panelMayShow())) closePanel(reevaluate = false)
        val show = SwitcherRules.shouldShow(session, front.projections, front.carLinkScreenInFront,
            canDrawOverlays(), preferences.floatingSwitcher, panelOpen = panel != null)
        val inputs = "show=$show phase=${(session as? SessionState.Active)?.phase?.javaClass?.simpleName} " +
            "projections=${front.projections} carLinkInFront=${front.carLinkScreenInFront} overlay=${canDrawOverlays()} " +
            "enabled=${preferences.floatingSwitcher} panel=${panel != null} prompt=${prompt != null}"
        if (inputs != lastDecision) {
            lastDecision = inputs
            Log.i(TAG, inputs)
            // The shared log only gets decisions that show the button or hide it: CarLink moving to
            // the front and back with nothing to show filled reports with noise (issue #2).
            if (show || lastLoggedShow) com.carlink.core.diagnostics.EventLog.add("Switcher", inputs)
            lastLoggedShow = show
        }
        if (show) showButton() else removeButton()
        refreshLook()
        refreshPanel()
    }

    private fun sessionEngine(): Engine? = session.engine

    // ---- Button -------------------------------------------------------------------------------

    private fun showButton() {
        if (button != null) return
        val geometry = geometry()
        val spot = restore(geometry)
        val view = ButtonWindow(themedContext(), windowManager, geometry.button, geometry.height, spot, buttonCallbacks) {
            Themed {
                val look = buttonLook
                // Fork: while OpenRadioFM plays, the button is the radio bar (the driver's prototype).
                val np = barNowPlaying
                if (np != null) SwitcherBar(np, barTemperature(buttonTemp), look.status, look.active)
                else SwitcherButton(look.engine, look.status, look.active, outsideTemp = buttonTemp, cover = buttonCover)
            }
        }
        view.contentDescription = app.getString(R.string.carlink_switcher_bubble)
        runCatching { view.show() }.onFailure {
            Log.w(TAG, "cannot add the button", it)
            return
        }
        button = view
        barShown = isBar(geometry.button, geometry.height)
        anchor = spot
        wake()
    }

    /** Fork: whether the button window is the radio bar right now. */
    private var barShown = false

    /**
     * Fork: the button becomes the radio bar when OpenRadioFM starts reporting (or back to the disc). The
     * spot keeps its place as a share of the free area, so a disc on the right edge becomes a bar ending there.
     */
    private fun reshapeButton() {
        val view = button ?: return
        val bar = barNowPlaying != null
        if (bar == barShown) return
        val (fx, fy) = geometry(bar = barShown).fractionOf(view.spot)
        val geometry = geometry(bar = bar)
        val spot = geometry.fromFraction(fx, fy)
        view.reshape(geometry.button, geometry.height, spot.x, spot.y)
        barShown = bar
        anchor = spot
        if (screenGeometry != null) screenGeometry = geometry
    }

    private fun removeButton() {
        closeWeather()
        main.removeCallbacks(fade)
        button?.remove()
        button = null
    }

    private val buttonCallbacks = object : ButtonWindow.Callbacks {
        override fun onTap(x: Float) = when {
            weather != null -> closeWeather()
            panel != null -> closePanel()
            // Fork: the bar's temperature and clock open the weather (the driver asked).
            barShown && geometry().let { barWeatherZone(x, it.button, it.height) } -> openWeather()
            // Fork: the rest of the bar (art and song) opens OpenRadioFM in one tap; the driver did not want
            // the panel in between (2026-12-14). The panel still opens from the round button.
            barShown && radioLaunch() != null -> panelActions.openRadio()
            else -> openPanel(wheel = false)
        }
        override fun onTouchStart() = wake()
        override fun onDrag(x: Int, y: Int): Spot = geometry().clampDrag(x, y)
        override fun onRelease(x: Int, y: Int) {
            val geometry = geometry()
            val spot = geometry.snapClear(x, y)
            button?.moveTo(spot.x, spot.y)
            anchor = spot
            store(geometry, spot)
            wake()
        }
    }

    /** The dot and the ring follow the session; a dot that needs the driver keeps the button at full strength. */
    private fun refreshLook() {
        val content = switcherContent(session.toLinkState(), 0, prompting = prompt != null)
        val look = ButtonLook(sessionEngine(), content.status, active = panel != null)
        if (look == buttonLook) return
        buttonLook = look
        wake()
    }

    /** Full opacity now; fades to [IDLE_ALPHA] after [IDLE_FADE_MS] without a touch, unless something needs the driver. */
    private fun wake() {
        val view = button ?: return
        view.animate().cancel()
        view.alpha = 1f
        main.removeCallbacks(fade)
        val needsDriver = buttonLook.active || buttonLook.status != SwitcherStatus.OK
        if (!needsDriver) main.postDelayed(fade, IDLE_FADE_MS)
    }

    private fun relayout() {
        val geometry = geometry()
        screenGeometry = geometry
        val spot = restore(geometry)
        button?.moveTo(spot.x, spot.y)
        anchor = spot
    }

    // ---- Wheel --------------------------------------------------------------------------------

    private fun controlsKey(): Int? = UnifiedSettingsStore(app).load().wheelKeys[WheelAction.CARLINK]

    /** CarPlay's screen asks first (DiPlay's hostKey hook): the learned "CarLink controls" button is CarLink's, never the phone's. */
    private fun hostKey(event: KeyEvent): Boolean {
        val toggles = controlsKeyToggles(controlsKey(), event.keyCode, event.action == KeyEvent.ACTION_UP, event.isCanceled) ?: return false
        if (toggles) main.post { onWheelKey() }
        return true
    }

    private val wheelGate = ToggleGate()

    /**
     * "CarLink controls" pressed over a projection or in the open panel: opens the panel focused on its
     * first row, or closes it. Every delivery of the button comes here, so a press that arrives twice
     * (see [ToggleGate]) cannot close and reopen the panel.
     */
    private fun onWheelKey() {
        if (!installed || !wheelGate.accept(SystemClock.uptimeMillis())) return
        when {
            weather != null -> closeWeather()
            panel != null -> closePanel()
            prompt != null -> Unit
            else -> openPanel(wheel = true)
        }
    }

    // ---- Panel --------------------------------------------------------------------------------

    /** Android Auto on a turning screen (phone, tablet) held upright cannot grow past about Medium. */
    private fun sizesThatGrow(engine: Engine): List<InterfaceSize>? {
        if (engine != Engine.ANDROID_AUTO || !com.carlink.core.detect.HeadUnitDetector.handheld(app)) return null
        val metrics = app.resources.displayMetrics
        val max = AaSessionSettings.turningMaxPercent(metrics.densityDpi, metrics.widthPixels, metrics.heightPixels)
        return AaSessionSettings.sizesThatGrow(max)
    }

    /** The picture's size as a percent (100 % = Small), the unit Smaller and Larger step in. */
    private fun sizePercent(engine: Engine, size: InterfaceSize, customPercent: Int): Int {
        val carPlay = engine == Engine.CARPLAY
        return when {
            size == InterfaceSize.CUSTOM && carPlay -> CarPlaySettingsPolicy.percentForWidth(AirPlayPersistence.loadWidthPhysicalMm(app))
            size == InterfaceSize.CUSTOM -> customPercent
            carPlay -> CarPlaySettingsPolicy.widthMm(size)?.let(CarPlaySettingsPolicy::percentForWidth) ?: 100
            else -> AaSessionSettings.sizePercent(size)
        }
    }

    /** Fork: the last outside temperature the stereo reported, or null. */
    private var outsideTemp: String? = null

    /** Fork: the same, for the button; its own state so a new reading redraws the button without waking it. */
    private var buttonTemp by mutableStateOf<String?>(null)

    private fun listenForOutsideTemp(application: Application) {
        val prefs = application.getSharedPreferences(PREFS_FORK, Context.MODE_PRIVATE)
        outsideTemp = prefs.getString(KEY_OUTSIDE_TEMP, null)
        buttonTemp = outsideTemp
        // Exported: it comes from another app. Harmless elsewhere: nothing else sends it.
        ContextCompat.registerReceiver(application, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val temp = intent.getStringExtra(EXTRA_OUTSIDE_TEMP)?.trim()
                if (temp.isNullOrEmpty() || temp == outsideTemp) return
                outsideTemp = temp
                buttonTemp = temp
                prefs.edit().putString(KEY_OUTSIDE_TEMP, temp).apply()
                panelUi = panelUi?.copy(outsideTemp = temp)
            }
        }, IntentFilter(ACTION_OUTSIDE_TEMP), ContextCompat.RECEIVER_EXPORTED)
    }

    /** Fork: what the button and panel show: the radio's or the phone's song ([sources] picks), and its cover. */
    private var nowPlaying: NowPlaying? = null
    /** Fork: what OpenRadioFM last said it is playing, and its art (cover, else the station's logo). */
    private var radioNowPlaying: NowPlaying? = null
    private var radioArt: ImageBitmap? = null
    /** Fork: what the phone plays over Android Auto (Spotify, iHeartRadio, …), and its cover. */
    private var phoneNowPlaying: NowPlaying? = null
    private var phoneArt: ImageBitmap? = null
    private var phoneArtSeq = 0
    private val sources = MediaSourcePicker()

    /** Fork: the song each cover belongs to ([songKey]), so a recent song never takes the previous song's cover. */
    private var radioArtKey: String? = null
    private var phoneArtKey: String? = null
    /** Fork: the last five songs heard, newest first, from whichever source was shown (the driver heard that one). */
    private var recentSongs: List<RecentSong> = emptyList()

    private fun songKey(np: NowPlaying): String? =
        if (np.artist.isBlank() || np.song.isBlank()) null else "${np.artist.trim().lowercase()}|${np.song.trim().lowercase()}"

    /** Puts the playing song at the top of [recentSongs] (once), and gives it its cover when the cover is its own. */
    private fun noteRecent(np: NowPlaying?, artKey: String?, art: ImageBitmap?) {
        val key = np?.let(::songKey) ?: return
        val cover = art.takeIf { artKey == key }
        val top = recentSongs.firstOrNull()
        val list = if (top != null && "${top.artist.trim().lowercase()}|${top.title.trim().lowercase()}" == key) {
            if (cover == null || top.cover === cover) return
            listOf(top.copy(cover = cover)) + recentSongs.drop(1)
        } else {
            val where = if (np.fromPhone) np.source else listOf(np.frequency, np.stationName).filter { it.isNotBlank() }.joinToString(" ")
            val song = RecentSong(np.artist.trim(), np.song.trim(), where, System.currentTimeMillis(), cover)
            (listOf(song) + recentSongs.filterNot { "${it.artist.trim().lowercase()}|${it.title.trim().lowercase()}" == key }).take(5)
        }
        recentSongs = list
        saveRecent(list)
    }

    /** Keeps the list's words (not the covers) between restarts. */
    private fun saveRecent(list: List<RecentSong>) {
        val a = org.json.JSONArray()
        list.forEach { a.put(org.json.JSONObject().put("artist", it.artist).put("title", it.title).put("source", it.source).put("at", it.at)) }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString("recent_songs", a.toString()).apply()
    }

    private fun restoreRecent() {
        recentSongs = runCatching {
            val a = org.json.JSONArray(app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString("recent_songs", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o ->
                RecentSong(o.optString("artist"), o.optString("title"), o.optString("source"), o.optLong("at"))
            } }
        }.getOrDefault(emptyList())
    }
    /** The same reading for the button, as state so the bar redraws when it changes. */
    private var barNowPlaying by mutableStateOf<NowPlaying?>(null)
    private var nowPlayingCover by mutableStateOf<ImageBitmap?>(null)
    /** The cover on the button; its own state so a new reading redraws the button without waking it. */
    private var buttonCover by mutableStateOf<ImageBitmap?>(null)
    private var coverUrlLoaded: String? = null
    /** The station's logo from OpenRadioFM: the art between songs, when there is no cover. */
    private var stationLogo: ImageBitmap? = null
    private var stationLogoHash = 0

    private fun listenForNowPlaying(application: Application) {
        // The bar comes back with the last station at once (the driver asked for the station always to be
        // there), and OpenRadioFM is asked to say what plays now: it answers only if it already runs.
        restoreRecent()
        restoreLastStation()
        // Exported: it comes from OpenRadioFM. Harmless elsewhere; nothing else sends this action.
        ContextCompat.registerReceiver(application, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                val np = NowPlaying(
                    frequency = intent.getStringExtra("freq")?.trim().orEmpty(),
                    band = intent.getStringExtra("band")?.trim().ifNullOrBlank("FM"),
                    station = intent.getStringExtra("station")?.trim().orEmpty(),
                    radioText = intent.getStringExtra("rt")?.trim().orEmpty(),
                    artist = intent.getStringExtra("artist")?.trim().orEmpty(),
                    song = intent.getStringExtra("song")?.trim().orEmpty(),
                    signal = intent.getIntExtra("signal", 0).coerceIn(0, 5),
                    playing = intent.getBooleanExtra("playing", true),
                    frequencyKhz = intent.getIntExtra("freq_khz", 0),
                    presets = radioPresets(intent),
                )
                radioNowPlaying = np
                sources.onRadio(np.playing, np.frequencyKhz)
                showSource()
                val logo = intent.getByteArrayExtra("logo")
                updateStationLogo(logo)
                loadCover(intent.getStringExtra("cover")?.trim().orEmpty())
                saveLastStation(np, logo)
            }
        }, IntentFilter(ACTION_NOW_PLAYING), ContextCompat.RECEIVER_EXPORTED)
        sendRadioControl("status")
        listenForPhoneMedia(application)
    }

    /** Fork: the phone's song over Android Auto, from ":aa" ([AaPhoneMedia]). Not exported: only CarLink's own process sends it. */
    private fun listenForPhoneMedia(application: Application) {
        ContextCompat.registerReceiver(application, object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (!intent.getBooleanExtra(AaPhoneMedia.EXTRA_ACTIVE, false)) {
                    phoneNowPlaying = null
                    phoneArt = null
                    phoneArtSeq = 0
                    sources.onPhoneGone()
                    showSource()
                    return
                }
                val playing = intent.getBooleanExtra(AaPhoneMedia.EXTRA_PLAYING, false)
                phoneNowPlaying = NowPlaying(
                    artist = intent.getStringExtra(AaPhoneMedia.EXTRA_ARTIST).orEmpty(),
                    song = intent.getStringExtra(AaPhoneMedia.EXTRA_SONG).orEmpty(),
                    album = intent.getStringExtra(AaPhoneMedia.EXTRA_ALBUM).orEmpty(),
                    // The app's name as the phone gives it; "Phone" when it gives none.
                    source = intent.getStringExtra(AaPhoneMedia.EXTRA_SOURCE)?.trim().ifNullOrBlank("Phone"),
                    band = "", signal = 0, playing = playing,
                )
                val seq = intent.getIntExtra(AaPhoneMedia.EXTRA_ART_SEQ, 0)
                if (seq != phoneArtSeq) {
                    phoneArtSeq = seq
                    if (seq == 0) phoneArt = null else loadPhoneArt(seq)
                }
                sources.onPhone(playing)
                showSource()
            }
        }, IntentFilter(AaPhoneMedia.ACTION_PHONE_MEDIA), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    /** Reads the phone's cover that ":aa" saved, off the main thread; a newer one may replace it meanwhile. */
    private fun loadPhoneArt(seq: Int) {
        scope.launch {
            val image = withContext(Dispatchers.IO) {
                runCatching {
                    val bytes = AaPhoneMedia.artFile(app).readBytes()
                    android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap()
                }.getOrNull()
            }
            if (seq != phoneArtSeq) return@launch
            phoneArt = image
            phoneArtKey = phoneNowPlaying?.let(::songKey)
            showSource()
        }
    }

    /** Fork: shows the source [sources] picked (the radio's song or the phone's) on the bar and the panel. */
    private fun showSource() {
        val phone = sources.active == MediaSource.PHONE && phoneNowPlaying != null
        val np = if (phone) phoneNowPlaying else radioNowPlaying
        val art = if (phone) phoneArt else radioArt
        noteRecent(np, if (phone) phoneArtKey else radioArtKey, art)
        nowPlaying = np
        barNowPlaying = np
        if (art !== nowPlayingCover) {
            nowPlayingCover = art
            buttonCover = art
        }
        panelUi = panelUi?.copy(nowPlaying = np, nowPlayingCover = art, recentSongs = recentSongs)
        reshapeButton()
    }

    // --- Fork: the weather screen behind the bar's clock (National Weather Service, no key).

    private var weather: PanelWindow? = null
    private var weatherUi by mutableStateOf<WeatherUi>(WeatherUi.Locating)
    private var weatherUpdated by mutableStateOf<String?>(null)
    private var radarFrames by mutableStateOf<List<RadarFrame>>(emptyList())
    private var radarFailed by mutableStateOf(false)
    private var radarAt = 0L
    private var radarLat = 0.0
    private var radarLon = 0.0
    private var radarNight = false
    private var radarZoomShown = 0
    /** The radar's zoom the driver picked under it, kept between drives. */
    private var radarZoom by mutableStateOf(NwsRadar.ZOOM_DEFAULT)
    private var radarJob: kotlinx.coroutines.Job? = null
    private var weatherJob: kotlinx.coroutines.Job? = null

    /** A forecast at start, then every 30 minutes (5 after a failure): kind to the Weather Service. */
    private fun startWeatherRefresh() {
        scope.launch {
            while (true) {
                val ok = refreshWeather(null)
                delay(if (ok) NwsWeather.FRESH_MS else 5 * 60_000L)
            }
        }
    }

    /**
     * Fork: the radar loop is fetched in the background from the start and every 10 minutes after
     * (a minute later when the car's place isn't known yet), so the weather screen opens with its
     * map already there (the driver asked).
     */
    private fun startRadarPreload() {
        scope.launch {
            while (true) {
                delay(if (preloadRadar()) 10 * 60_000L else 60_000L)
            }
        }
    }

    private suspend fun preloadRadar(): Boolean {
        if (weather == null) {
            radarZoom = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("weather_radar_zoom", NwsRadar.ZOOM_DEFAULT)
                .coerceIn(NwsRadar.ZOOM_OUT_MOST, NwsRadar.ZOOM_IN_MOST)
        }
        val where = NwsWeather.location(app) ?: return false
        loadRadar(where.latitude, where.longitude)
        return true
    }

    private suspend fun refreshWeather(known: android.location.Location?): Boolean {
        if (weatherUi !is WeatherUi.Ready) weatherUi = WeatherUi.Locating
        val where = known ?: NwsWeather.location(app)
        if (where == null) {
            if (weatherUi !is WeatherUi.Ready) weatherUi = WeatherUi.NoLocation
            return false
        }
        if (weatherUi !is WeatherUi.Ready) weatherUi = WeatherUi.Loading
        return runCatching { NwsWeather.report(where.latitude, where.longitude, android.text.format.DateFormat.is24HourFormat(app)) }
            .fold({ report ->
                weatherUi = WeatherUi.Ready(report)
                weatherUpdated = android.text.format.DateFormat.getTimeFormat(app).format(java.util.Date(report.fetchedAt))
                true
            }, {
                Log.w(TAG, "weather: ${it.message}")
                if (weatherUi !is WeatherUi.Ready) weatherUi = WeatherUi.Failed
                false
            })
    }

    /** Night as the bar shows it: the stereo's headlights, else the theme setting, else Android's. */
    private fun weatherNight(): Boolean = com.carlink.core.connection.StereoLights.night.value ?: when (preferences.themeMode) {
        com.carlink.app.ui.theme.ThemeMode.DARK -> true
        com.carlink.app.ui.theme.ThemeMode.LIGHT -> false
        else -> (app.resources.configuration.uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK) ==
            android.content.res.Configuration.UI_MODE_NIGHT_YES
    }

    private fun openWeather() {
        if (weather != null) return
        radarZoom = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("weather_radar_zoom", NwsRadar.ZOOM_DEFAULT)
            .coerceIn(NwsRadar.ZOOM_OUT_MOST, NwsRadar.ZOOM_IN_MOST)
        val view = PanelWindow(themedContext(), windowManager, place = null, onBack = ::closeWeather, onClose = ::closeWeather,
            onActivity = ::restartWeatherIdle, focusable = front.projections.isEmpty()) {
            Themed {
                val lat = if (radarLat != 0.0) radarLat else (weatherUi as? WeatherUi.Ready)?.report?.lat ?: 43.0
                val zoom = com.carlink.app.ui.switcher.RadarZoom(
                    stringResource(R.string.carlink_weather_radar_miles, NwsRadar.milesAcross(radarZoom, lat)),
                    onIn = if (radarZoom < NwsRadar.ZOOM_IN_MOST) ({ zoomRadar(+1) }) else null,
                    onOut = if (radarZoom > NwsRadar.ZOOM_OUT_MOST) ({ zoomRadar(-1) }) else null)
                WeatherOverlay(weatherUi, weatherUpdated, onClose = ::closeWeather, radarZoom = zoom,
                    onHome = { closeWeather(); panelActions.openHome() }) { modifier ->
                    RadarLoop(radarFrames, radarFailed, modifier)
                }
            }
        }
        runCatching { view.show() }.onFailure {
            Log.w(TAG, "cannot add the weather", it)
            return
        }
        weather = view
        restartWeatherIdle()
        // Where the car is now: the forecast catches up if it moved ~10 miles since, and the radar centres on it.
        if (weatherJob?.isActive != true) weatherJob = scope.launch {
            val where = NwsWeather.location(app)
            val ready = (weatherUi as? WeatherUi.Ready)?.report
            val moved = where != null && ready != null && NwsWeather.distance(ready.lat, ready.lon, where.latitude, where.longitude) > 16_000f
            if (ready == null || moved || System.currentTimeMillis() - ready.fetchedAt >= NwsWeather.FRESH_MS) refreshWeather(where)
            if (where != null && weather != null) loadRadar(where.latitude, where.longitude)
            else if (where == null) radarFailed = true
        }
    }

    /** A zoom button under the radar: one step in (+1) or out (-1), kept, and the loop redrawn there. */
    private fun zoomRadar(step: Int) {
        val z = (radarZoom + step).coerceIn(NwsRadar.ZOOM_OUT_MOST, NwsRadar.ZOOM_IN_MOST)
        if (z == radarZoom) return
        radarZoom = z
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("weather_radar_zoom", z).apply()
        if (radarLat != 0.0 || radarLon != 0.0) {
            radarJob?.cancel()
            loadRadar(radarLat, radarLon)
        }
    }

    /** Fork: the weather screen closes itself 20 seconds after the last touch (the driver asked). */
    private val weatherIdle = Runnable { closeWeather() }

    private fun restartWeatherIdle() {
        main.removeCallbacks(weatherIdle)
        if (weather != null) main.postDelayed(weatherIdle, 20_000L)
    }

    private fun closeWeather() {
        main.removeCallbacks(weatherIdle)
        val view = weather ?: return
        weather = null
        view.remove()
    }

    /** The loop for [lat],[lon]; the last one is kept while under 5 minutes old, the car under 3 km away (always the day map). */
    private fun loadRadar(lat: Double, lon: Double) {
        // The map stays in day colours at night (the driver asked); the rest of the weather screen still follows night.
        val night = false
        val zoom = radarZoom
        if (radarFrames.isNotEmpty() && System.currentTimeMillis() - radarAt < 5 * 60_000L && night == radarNight && zoom == radarZoomShown &&
            NwsWeather.distance(radarLat, radarLon, lat, lon) < 3_000f) return
        if (radarJob?.isActive == true) return
        radarFailed = false
        if (zoom != radarZoomShown) radarFrames = emptyList()
        radarLat = lat; radarLon = lon
        radarJob = scope.launch {
            runCatching { NwsRadar.loop(app, lat, lon, night, android.text.format.DateFormat.is24HourFormat(app), zoom) }
                .onSuccess {
                    if (zoom != radarZoom) return@onSuccess
                    radarFrames = it
                    radarAt = System.currentTimeMillis(); radarNight = night; radarZoomShown = zoom
                }
                .onFailure {
                    Log.w(TAG, "radar: ${it.message}")
                    if (radarFrames.isEmpty()) radarFailed = true
                }
        }
    }

    /** Fork: the last station's key, so it is written only when the station (not the song or signal) changes. */
    private var savedStationKey: String? = null

    /** Fork: keeps the station (not the song) and its logo, for [restoreLastStation] after a restart. */
    private fun saveLastStation(np: NowPlaying, logo: ByteArray?) {
        val key = "${np.frequencyKhz}|${np.station}|${np.presets}|${np.playing}|${logo?.contentHashCode()}"
        if (key == savedStationKey || np.frequency.isBlank()) return
        savedStationKey = key
        val presets = org.json.JSONArray().apply {
            np.presets.forEach { put(org.json.JSONObject().put("khz", it.frequencyKhz).put("name", it.name)) }
        }
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString("np_freq", np.frequency).putString("np_band", np.band).putString("np_station", np.station)
            .putInt("np_khz", np.frequencyKhz).putBoolean("np_playing", np.playing).putString("np_presets", presets.toString())
            .apply()
        val file = java.io.File(app.filesDir, LAST_LOGO_FILE)
        runCatching { if (logo != null) file.writeBytes(logo) else file.delete() }
    }

    private fun restoreLastStation() {
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val frequency = prefs.getString("np_freq", null)?.takeIf { it.isNotBlank() } ?: return
        val presets = runCatching {
            val a = org.json.JSONArray(prefs.getString("np_presets", "[]"))
            (0 until a.length()).map { a.getJSONObject(it).let { o -> RadioPreset(o.optInt("khz"), o.optString("name")) } }
        }.getOrDefault(emptyList())
        val np = NowPlaying(frequency = frequency, band = prefs.getString("np_band", "FM") ?: "FM",
            station = prefs.getString("np_station", "") ?: "", signal = 0, playing = prefs.getBoolean("np_playing", true),
            frequencyKhz = prefs.getInt("np_khz", 0), presets = presets)
        radioNowPlaying = np
        sources.onRadio(np.playing, np.frequencyKhz, restored = true)
        showSource()
        val logo = runCatching { java.io.File(app.filesDir, LAST_LOGO_FILE).takeIf { it.isFile }?.readBytes() }.getOrNull()
        updateStationLogo(logo)
    }

    /** Fork: OpenRadioFM's saved presets for the playing band, in slot order (none from an older OpenRadioFM). */
    private fun radioPresets(intent: Intent): List<RadioPreset> {
        val khz = intent.getIntArrayExtra("presets_khz") ?: return emptyList()
        val names = intent.getStringArrayExtra("preset_names")
        return khz.mapIndexed { i, f -> RadioPreset(f, names?.getOrNull(i)?.trim().orEmpty()) }.filter { it.frequencyKhz > 0 }
    }

    private fun String?.ifNullOrBlank(fallback: String) = if (this.isNullOrBlank()) fallback else this

    /** Decodes a new station logo (only when its bytes change); shown at once if no song cover is up. */
    private fun updateStationLogo(png: ByteArray?) {
        val hash = png?.contentHashCode() ?: 0
        if (hash == stationLogoHash) return
        stationLogoHash = hash
        stationLogo = png?.let { runCatching { android.graphics.BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }.getOrNull() }
        if (coverUrlLoaded == null) showArt(stationLogo)
    }

    private fun showArt(image: ImageBitmap?) {
        if (image === stationLogo) radioArtKey = null // the logo is no song's cover
        radioArt = image
        showSource()
    }

    /** The cover URL whose download last failed, and when: retried after [COVER_RETRY_MS] while that song plays. */
    private var coverFailedUrl: String? = null
    /** The cover URL OpenRadioFM last sent ("" or null: none). */
    private var coverWanted: String? = null
    private var coverFailedAt = 0L
    /** The last song the log was told about, so each song's cover is logged once (not at every signal report). */
    private var coverLoggedKey: String? = null

    /**
     * Loads the Deezer cover URL off the main thread (once per URL) and shows it on the button and panel.
     * With no song (between songs, a station's own text) or a failed download, the station's logo shows.
     * A failed download (weak data in the car) is tried again on a later report, at most every [COVER_RETRY_MS].
     */
    private fun loadCover(url: String) {
        if (url.isEmpty()) {
            coverUrlLoaded = null
            coverWanted = null
            logCover(null, "none from OpenRadioFM (yet)")
            showArt(stationLogo)
            return
        }
        coverWanted = url
        if (url == coverUrlLoaded) return
        if (url == coverFailedUrl && SystemClock.elapsedRealtime() - coverFailedAt < COVER_RETRY_MS) return
        coverUrlLoaded = url
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val conn = (java.net.URL(url).openConnection() as java.net.HttpURLConnection).apply {
                        connectTimeout = 8_000; readTimeout = 8_000
                    }
                    try {
                        conn.inputStream.use { android.graphics.BitmapFactory.decodeStream(it) }
                            ?: error("not an image (HTTP ${conn.responseCode})")
                    } finally {
                        conn.disconnect()
                    }
                }
            }
            // A newer reading may have replaced this URL while it loaded.
            if (url != coverUrlLoaded) return@launch
            val bitmap = result.getOrNull()
            if (bitmap != null) {
                if (coverFailedUrl == url) coverFailedUrl = null
                logCover(url, "downloaded")
                radioArtKey = radioNowPlaying?.let(::songKey)
                showArt(bitmap.asImageBitmap())
            } else {
                val e = result.exceptionOrNull()
                // Forget it, so a later report (OpenRadioFM sends one every few seconds) tries again.
                coverUrlLoaded = null
                coverFailedUrl = url
                coverFailedAt = SystemClock.elapsedRealtime()
                logCover(url, "download failed (${e?.javaClass?.simpleName}: ${e?.message}), trying again in ${COVER_RETRY_MS / 1000} s", always = true)
                showArt(stationLogo)
                // Also on a timer, in case OpenRadioFM goes quiet: only while this is still the song's cover.
                main.postDelayed({ if (coverWanted == url && coverUrlLoaded == null) loadCover(url) }, COVER_RETRY_MS + 100)
            }
        }
    }

    /** One connection-log line per song's cover (each failed try is logged). */
    private fun logCover(url: String?, what: String, always: Boolean = false) {
        val np = radioNowPlaying
        val song = np?.let { listOf(it.artist, it.song).filter(String::isNotBlank).joinToString(" / ") }.orEmpty()
        if (url == null && song.isEmpty()) return // between songs: nothing to say
        val key = "$song|$url|$what"
        if (!always && key == coverLoggedKey) return
        coverLoggedKey = key
        com.carlink.core.diagnostics.EventLog.add("CarLink", "radio cover: $what${if (song.isNotEmpty()) " for $song" else ""}")
    }

    /** Fork: send a control to OpenRadioFM; it plays on under the projection, so the driver stays in the picture. */
    private fun sendRadioControl(cmd: String, frequencyKhz: Int = 0) {
        runCatching {
            app.sendBroadcast(Intent(ACTION_REMOTE_CONTROL).setPackage(RADIO_PACKAGE).putExtra("cmd", cmd).apply {
            if (frequencyKhz > 0) putExtra("freq_khz", frequencyKhz)
        })
        }.onFailure { Log.w(TAG, "cannot send radio control $cmd", it) }
    }

    private fun showingPhone() = nowPlaying?.fromPhone == true

    private fun phoneKey(keyCode: Int) = AaPhoneMedia.pressKey(app, keyCode)

    /** Fork: OpenRadioFM's launch intent, or null when it isn't installed. */
    private fun radioLaunch(): Intent? = runCatching { app.packageManager.getLaunchIntentForPackage(RADIO_PACKAGE) }.getOrNull()

    private fun buildUi(wheel: Boolean): SwitcherUi? {
        val engine = sessionEngine() ?: return null
        val settings = UnifiedSettingsStore(app).load()
        val active = session as? SessionState.Active
        return SwitcherUi(
            link = session.toLinkState(),
            // Core's time of the picture (uptime), as Home shows it, so a restarted CarLink keeps the real duration.
            connectedSince = active?.connectedAt?.let { it + SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() },
            reconnecting = active != null && active.phase != SessionState.Phase.Connected && active.request == connectedRequest,
            otherPhones = candidates(),
            usbKinds = com.carlink.app.ui.premium.usbPhoneKinds(app),
            interfaceSize = settings.interfaceSize,
            sizesThatGrow = sizesThatGrow(engine),
            sizePercent = sizePercent(engine, settings.interfaceSize, settings.customSizePercent),
            sizeRange = if (engine == Engine.CARPLAY) CarPlaySettingsPolicy.CUSTOM_PERCENT_RANGE else AaSessionSettings.CUSTOM_PERCENT_RANGE,
            sizePending = sizePending,
            dimmer = ScreenDimmer.level,
            wheel = wheel,
            radioApp = radioLaunch() != null,
            outsideTemp = outsideTemp,
            nowPlaying = nowPlaying,
            nowPlayingCover = nowPlayingCover,
            recentSongs = recentSongs,
        )
    }

    private fun openPanel(wheel: Boolean) {
        if (panel != null || !panelMayShow()) return
        val ui = buildUi(wheel) ?: return
        val geometry = geometry()
        screenGeometry = geometry
        anchor = button?.spot ?: restore(geometry)
        val repository = PhonesRepository(app).also { it.start() }
        phones = repository
        allPhones = repository.phones.value
        panelUi = ui.copy(otherPhones = candidates())
        val view = PanelWindow(themedContext(), windowManager, place = null, onBack = ::onBack, onClose = ::onWheelKey,
            focusable = front.projections.isEmpty(),
            onActivity = ::restartPanelIdle, keyFor = { code -> panelKey(UnifiedSettingsStore(app).load().wheelKeys, code) }) {
            Themed {
                val shown = panelUi ?: return@Themed
                val screen = screenGeometry ?: return@Themed
                SwitcherOverlay(shown, panelActions, anchor, screen.button, screen.insets, onOutside = { closePanel() },
                    buttonHeightPx = screen.height)
            }
        }
        runCatching { view.show() }.onFailure {
            Log.w(TAG, "cannot add the panel", it)
            repository.stop()
            phones = null
            panelUi = null
            return
        }
        panel = view
        restartPanelIdle()
        phonesJob = scope.launch {
            repository.phones.collect { list ->
                allPhones = list
                refreshPanel()
            }
        }
        evaluate()
    }

    private fun restartPanelIdle() {
        main.removeCallbacks(panelIdle)
        if (panel != null) main.postDelayed(panelIdle, SwitcherRules.PANEL_IDLE_MS)
    }

    private fun candidates(): List<PairedPhone> {
        val request = when (val s = session) {
            is SessionState.Active -> s.request
            is SessionState.Failed -> s.request
            else -> return emptyList()
        }
        return switchCandidates(allPhones, request.phoneAddress, request.phoneName, request.engine)
    }

    /** The session moved on (a reconnect, a failure, a new phone in the list): the open panel follows it. */
    private fun refreshPanel() {
        val ui = panelUi ?: return
        val link = session.toLinkState()
        // A confirmation about a session that stopped running no longer applies.
        val page = if (link.stage != ui.link.stage && ui.page != SwitcherPage.SIZE) SwitcherPage.MAIN else ui.page
        val active = session as? SessionState.Active
        panelUi = ui.copy(link = link, page = page,
            connectedSince = active?.connectedAt?.let { it + SystemClock.elapsedRealtime() - SystemClock.uptimeMillis() },
            reconnecting = active != null && active.phase != SessionState.Phase.Connected && active.request == connectedRequest,
            otherPhones = candidates(), usbKinds = com.carlink.app.ui.premium.usbPhoneKinds(app), sizePending = sizePending)
    }

    private fun onBack() {
        val ui = panelUi
        when {
            ui == null -> closePanel()
            ui.page == SwitcherPage.CONFIRM_SWITCH && ui.otherPhones.size > 1 -> panelUi = ui.copy(page = SwitcherPage.PHONES)
            ui.page != SwitcherPage.MAIN -> panelUi = ui.copy(page = SwitcherPage.MAIN)
            else -> closePanel()
        }
    }

    private fun closePanel(reevaluate: Boolean = true) {
        val view = panel ?: return
        panel = null
        main.removeCallbacks(panelIdle)
        phonesJob?.cancel()
        phonesJob = null
        phones?.stop()
        phones = null
        view.remove()
        panelUi = null
        if (reevaluate) evaluate()
    }

    /** CarPlay's live size, or Android Auto's: true when the picture took it now. */
    private fun applied(live: Boolean) {
        sizePending = !live
        panelUi = panelUi?.copy(sizePending = sizePending)
    }

    private val panelActions = object : SwitcherActions {
        override fun showPage(page: SwitcherPage) {
            panelUi = panelUi?.copy(page = page)
        }

        override fun askSwitch(phone: PairedPhone) {
            panelUi = panelUi?.copy(page = SwitcherPage.CONFIRM_SWITCH, confirmPhone = phone)
        }

        override fun switchTo(phone: PairedPhone) {
            closePanel()
            Connection.get(app).connect(phone.address, phone.kind, phone.name)
        }

        override fun setDimmer(level: Int) {
            val wasOff = ScreenDimmer.level == 0
            ScreenDimmer.set(app, level)
            // The dimmer's window is added on top of everything: the button and the panel go back above it.
            // Posted: this runs inside a click on the panel's own window, which restacking detaches.
            if (wasOff && ScreenDimmer.level > 0) main.post {
                button?.restack()
                panel?.restack()
            }
            panelUi = panelUi?.copy(dimmer = ScreenDimmer.level)
        }

        override fun setInterfaceSize(size: InterfaceSize) {
            val store = UnifiedSettingsStore(app)
            val settings = store.load()
            store.save(settings.copy(interfaceSize = size))
            val engine = panelUi?.engineOrNull() ?: return
            panelUi = panelUi?.copy(interfaceSize = size, sizePercent = sizePercent(engine, size, settings.customSizePercent))
            // The size is agreed when the session starts. A session that can take it live (Android Auto
            // on a turning screen; CarPlay up to the width it started with) switches now; otherwise the
            // size is saved and the page offers "Reconnect with the new size", the driver's choice.
            if (engine == Engine.CARPLAY) {
                val mm = CarPlaySettingsPolicy.widthMm(size)
                applied(mm != null && CarPlayHostIntegration.setInterfaceSizeLive(mm))
                return
            }
            AaLiveSize.request(app, AaSessionSettings.sizePercent(size), ::applied)
        }

        override fun setSizePercent(percent: Int) {
            val engine = panelUi?.engineOrNull() ?: return
            val store = UnifiedSettingsStore(app)
            val settings = store.load()
            val carPlay = engine == Engine.CARPLAY
            // The same Custom size Settings uses (DiPlay's width; Android Auto's percent with Automatic DPI), and
            // the matching size for the other engine, so Custom looks alike on both.
            val widthMm = if (carPlay) CarPlaySettingsPolicy.widthForPercent(percent) else AaSessionSettings.carPlayWidthForPercent(percent)
            val aaPercent = if (carPlay) AaSessionSettings.percentForCarPlayWidth(widthMm) else percent
            AirPlayPersistence.saveWidthPhysicalMm(app, widthMm)
            store.save(settings.copy(interfaceSize = InterfaceSize.CUSTOM, customSizePercent = aaPercent))
            if (!carPlay) com.carlink.core.engine.AndroidAutoSettings.write(app, android.os.Bundle().apply { putInt("dpi-pixel-density", 0) })
            panelUi = panelUi?.copy(interfaceSize = InterfaceSize.CUSTOM, sizePercent = percent)
            if (carPlay) applied(CarPlayHostIntegration.setInterfaceSizeLive(widthMm))
            else AaLiveSize.request(app, aaPercent, ::applied)
        }

        override fun reconnectForSize() {
            sizePending = false
            closePanel()
            Connection.get(app).retry()
        }

        override fun openStereoLauncher() {
            closePanel()
            runCatching {
                app.startActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }.onFailure { Log.w(TAG, "cannot open the stereo's launcher", it) }
        }

        override fun openRadio() {
            closePanel()
            val launch = radioLaunch() ?: return
            runCatching { app.startActivity(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                .onFailure { Log.w(TAG, "cannot open the radio", it) }
        }

        // Fork: back / play-pause / next go to whichever source the panel shows (the phone's are its media keys).
        override fun radioSeekDown() = if (showingPhone()) phoneKey(android.view.KeyEvent.KEYCODE_MEDIA_PREVIOUS) else sendRadioControl("seek_down")
        override fun radioSeekUp() = if (showingPhone()) phoneKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT) else sendRadioControl("seek_up")
        override fun radioPrevPreset() = sendRadioControl("prev_preset")
        override fun radioNextPreset() = sendRadioControl("next_preset")
        override fun radioPlayPause() = if (showingPhone()) phoneKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) else sendRadioControl("toggle")
        override fun radioTune(frequencyKhz: Int) = sendRadioControl("tune", frequencyKhz)
        override fun dismiss() = closePanel()

        override fun openHome() {
            closePanel()
            runCatching {
                app.startActivity(Intent(app, HomeActivity::class.java)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
            }.onFailure { Log.w(TAG, "cannot open Home", it) }
        }

        override fun retry() {
            closePanel()
            Connection.get(app).retry()
        }

        override fun disconnect() {
            closePanel()
            Connection.get(app).disconnect()
        }
    }

    private fun SwitcherUi.engineOrNull(): Engine? = link.engine

    // ---- Switch prompt ------------------------------------------------------------------------

    private fun showPrompt(request: SessionRequest) {
        if (prompt != null) {
            if (promptRequest != request) {
                promptRequest = request
                restartAutoDecline()
            }
            return
        }
        closePanel(reevaluate = false)
        promptRequest = request
        val geometry = geometry()
        screenGeometry = geometry
        anchor = button?.spot ?: restore(geometry)
        restartAutoDecline()
        val gap = (16 * canvasDensity(min(geometry.screenWidth, geometry.screenHeight))).toInt()
        val view = PanelWindow(themedContext(), windowManager,
            place = { w, h -> panelSpot(anchor, geometry.button, w, h, geometry.screenWidth, geometry.screenHeight, geometry.insets, gap,
                buttonHeight = geometry.height) },
            onBack = ::declineSwitch, keyFor = { code ->
                // A stray wheel press must not answer the question: the controls button does nothing here.
                if (code == controlsKey()) PanelKey.Pass else panelKey(UnifiedSettingsStore(app).load().wheelKeys, code)
            }) {
            Themed {
                val asked = promptRequest ?: return@Themed
                val current = sessionEngine() ?: if (asked.engine == Engine.CARPLAY) Engine.ANDROID_AUTO else Engine.CARPLAY
                // Room for the card's shadow inside its own window.
                SwitchPromptCard(
                    phoneName = asked.phoneName ?: app.getString(R.string.carlink_switcher_phone_fallback),
                    newEngine = asked.engine, currentEngine = current, newTransport = asked.transport,
                    deadline = promptDeadline, totalMillis = SwitcherRules.SWITCH_PROMPT_TIMEOUT_MS,
                    onSwitch = ::acceptSwitch, onDecline = ::declineSwitch, modifier = Modifier.padding(20.dp),
                )
            }
        }
        runCatching { view.show() }.onFailure {
            Log.w(TAG, "cannot add the switch prompt", it)
            promptRequest = null
            main.removeCallbacks(autoDecline)
            return
        }
        prompt = view
    }

    private fun restartAutoDecline() {
        main.removeCallbacks(autoDecline)
        promptDeadline = SystemClock.uptimeMillis() + SwitcherRules.SWITCH_PROMPT_TIMEOUT_MS
        main.postDelayed(autoDecline, SwitcherRules.SWITCH_PROMPT_TIMEOUT_MS)
    }

    private fun removePrompt() {
        main.removeCallbacks(autoDecline)
        val view = prompt ?: return
        prompt = null
        promptRequest = null
        view.remove()
    }

    private fun acceptSwitch() {
        main.removeCallbacks(autoDecline)
        Connection.get(app).acceptSwitch()
    }

    private fun declineSwitch() {
        main.removeCallbacks(autoDecline)
        Connection.get(app).declineSwitch()
    }

    // ---- Geometry and theme -------------------------------------------------------------------

    private fun profile(): UiProfile = UiProfileDetector.detect(app, preferences.uiProfileMode)

    @Composable
    private fun Themed(content: @Composable () -> Unit) {
        // Fork: on a stereo that reports its headlights, Follow system follows them (as Android Auto's
        // picture does): the stereo's Android day/night does not change with the lights.
        val lights by com.carlink.core.connection.StereoLights.night.collectAsState()
        val mode = preferences.themeMode.let { m ->
            if (m == com.carlink.app.ui.theme.ThemeMode.FOLLOW_SYSTEM && lights != null)
                (if (lights == true) com.carlink.app.ui.theme.ThemeMode.DARK else com.carlink.app.ui.theme.ThemeMode.LIGHT)
            else m
        }
        CarLinkTheme(profile(), mode, preferences.interfaceScale,
            com.carlink.app.ui.theme.RenderingPolicy.lite(app, preferences.renderingMode), content)
    }

    private fun themedContext(): Context = ContextThemeWrapper(windowContext, R.style.Theme_CarLink)

    /** The screen, its bars and the button's size, in pixels; [bar]: the radio bar's size instead of the disc's (fork). */
    private fun geometry(bar: Boolean = barNowPlaying != null): ButtonGeometry {
        val (width, height, insets) = screen()
        val unit = canvasDensity(min(width, height))
        val edge = (ButtonGeometry.EDGE_DP * unit).toInt()
        val disc = (ButtonGeometry.TOUCH_DP * unit).toInt()
        // The bar never runs wider than the screen between its bars and edges (a phone in portrait).
        val barWidth = (ButtonGeometry.BAR_WIDTH_DP * unit).toInt().coerceAtMost(width - insets.left - insets.right - 2 * edge)
        val barHeight = (ButtonGeometry.BAR_HEIGHT_DP * unit).toInt()
        val isBar = bar && barWidth > barHeight
        return ButtonGeometry(width, height, button = if (isBar) barWidth else disc, edge = edge,
            rightHandDrive = UnifiedSettingsStore(app).load().rightHandDrive, insets = insets, height = if (isBar) barHeight else disc,
            topFlush = isBar)
    }

    /** Pixels per CarLink dp, the same scale CarLinkTheme uses (car canvas: 810dp short side). */
    private fun canvasDensity(shortSidePx: Int): Float {
        val scale = preferences.interfaceScale.coerceIn(0.85f, 1.35f)
        return if (profile() == UiProfile.CAR) shortSidePx / 810f * scale else app.resources.displayMetrics.density * scale
    }

    @Suppress("DEPRECATION")
    private fun screen(): Triple<Int, Int, SafeInsets> {
        if (Build.VERSION.SDK_INT >= 30) {
            // A window context's current metrics are the area its overlay windows get: the display.
            val metrics = windowManager.currentWindowMetrics
            val bars = metrics.windowInsets.getInsetsIgnoringVisibility(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            return Triple(metrics.bounds.width(), metrics.bounds.height(),
                SafeInsets(bars.left, bars.top, bars.right, bars.bottom))
        }
        val real = DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }
        fun dimen(name: String) = app.resources.getIdentifier(name, "dimen", "android")
            .takeIf { it != 0 }?.let { app.resources.getDimensionPixelSize(it) } ?: 0
        return Triple(real.widthPixels, real.heightPixels,
            SafeInsets(top = dimen("status_bar_height"), bottom = dimen("navigation_bar_height")))
    }

    /** The stored spot for the running engine in this orientation, or the passenger-side default. */
    private fun restore(geometry: ButtonGeometry): Spot {
        val engine = sessionEngine() ?: promptRequest?.engine ?: return geometry.default()
        val key = SwitcherRules.positionKey(engine, geometry.landscape)
        val prefs = app.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (!prefs.contains("x_$key")) return geometry.default()
        return geometry.fromFraction(prefs.getFloat("x_$key", 1f), prefs.getFloat("y_$key", ButtonGeometry.DEFAULT_Y))
    }

    private fun store(geometry: ButtonGeometry, spot: Spot) {
        val engine = sessionEngine() ?: return
        val key = SwitcherRules.positionKey(engine, geometry.landscape)
        val (fx, fy) = geometry.fractionOf(spot)
        app.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putFloat("x_$key", fx).putFloat("y_$key", fy).apply()
    }

    /** A window context for overlays (API 30+), so the windows follow the display's configuration. */
    private fun createWindowContext(): Context {
        if (Build.VERSION.SDK_INT < 30) return app
        val display = app.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY) ?: return app
        return app.createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null)
    }
}
