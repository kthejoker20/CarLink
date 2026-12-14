package com.carlink.app.gallery

import android.os.SystemClock
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import com.carlink.app.switcher.ButtonGeometry
import com.carlink.app.switcher.SafeInsets
import com.carlink.app.switcher.Spot
import com.carlink.app.ui.switcher.SwitchPromptCard
import com.carlink.app.ui.switcher.SwitcherActions
import com.carlink.app.ui.switcher.SwitcherButton
import com.carlink.app.ui.switcher.SwitcherOverlay
import com.carlink.app.ui.switcher.SwitcherPage
import com.carlink.app.ui.switcher.SwitcherStatus
import com.carlink.app.ui.switcher.SwitcherUi
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkNotice
import com.carlink.core.core.LinkNoticeKind
import com.carlink.core.core.LinkProblem
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.settings.InterfaceSize
import com.carlink.core.settings.WirelessPath

private val switcherConfigs = setOf("car-landscape", "tablet", "tablet-landscape", "tablet-portrait")

private object GallerySwitcherActions : SwitcherActions

/** Where the button sits in a frame, as a share of the free area (the device stores the same fractions). */
private val galleryNowPlaying = com.carlink.app.ui.switcher.NowPlaying(frequency = "96.1", band = "FM", station = "The Rock",
    artist = "Pantera", song = "Domination", signal = 4, playing = true, frequencyKhz = 96100,
    presets = listOf(com.carlink.app.ui.switcher.RadioPreset(93300, "KXBX"), com.carlink.app.ui.switcher.RadioPreset(96100, "The Rock"),
        com.carlink.app.ui.switcher.RadioPreset(98500, "Alice"), com.carlink.app.ui.switcher.RadioPreset(101900),
        com.carlink.app.ui.switcher.RadioPreset(103500, "Hits"), com.carlink.app.ui.switcher.RadioPreset(106700, "Country")))

/** Fork: the panel's recent songs, radio and phone mixed, newest first. */
private val galleryRecent = listOf(
    com.carlink.app.ui.switcher.RecentSong("Pantera", "Domination", "96.1 The Rock", 1_765_300_000_000),
    com.carlink.app.ui.switcher.RecentSong("Foo Fighters", "Everlong", "Spotify", 1_765_299_700_000),
    com.carlink.app.ui.switcher.RecentSong("Mötley Crüe", "Home Sweet Home", "102.9 The HOG!", 1_765_299_400_000),
    com.carlink.app.ui.switcher.RecentSong("Candlebox", "Far Behind", "102.9 The HOG!", 1_765_299_100_000),
    com.carlink.app.ui.switcher.RecentSong("Journey", "Separate Ways (Worlds Apart)", "iHeartRadio", 1_765_298_800_000),
)

/** Fork: Spotify playing on the phone over Android Auto. */
private val galleryPhonePlaying = com.carlink.app.ui.switcher.NowPlaying(band = "", artist = "Foo Fighters", song = "Everlong",
    album = "The Colour and the Shape", source = "Spotify", playing = true)

private enum class At(val fx: Float, val fy: Float) { RIGHT(1f, 0.33f), LEFT(0f, 0.7f), RIGHT_LOW(1f, 0.6f), TOP(0.5f, 0f) }

/**
 * The floating switcher over a stand-in for the phone's picture (the real windows are overlays above
 * CarPlay / Android Auto): the button at rest, its panel opened beside it (placed by the same
 * panelSpot the overlay uses), the second-level pages, the confirmations and the USB switch prompt.
 */
/** Fork: the weather screen's sample: the recorded NWS answers in test resources, read as the app reads them. */
private fun galleryWeather(): com.carlink.app.switcher.WeatherUi {
    fun json(n: String) = org.json.JSONObject(object {}.javaClass.getResource("/weather/$n")!!.readText())
    val now = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).parse("2026-12-08T15:30:00-06:00")!!.time
    val w = com.carlink.app.switcher.NwsWeather
    return com.carlink.app.switcher.WeatherUi.Ready(com.carlink.app.switcher.WeatherReport("Milwaukee, WI",
        w.parseHours(json("hourly.json"), now, false), w.parseDays(json("forecast.json"), "2026-12-08"), "KMKX", now))
}

internal fun switcherEntries(): List<GalleryEntry> = with(HomeFakes) {
    val connected = LinkState(LinkStage.CONNECTED, Engine.CARPLAY, Transport.WIRELESS, "Ayush’s iPhone", 4, 4,
        path = WirelessPath.WIFI_DIRECT)
    fun ui(page: SwitcherPage = SwitcherPage.MAIN, since: Long) = SwitcherUi(
        link = connected, connectedSince = since, otherPhones = listOf(pixel.copy(name = "Pixel 9")),
        usbKinds = setOf(PhoneKind.ANDROID), page = page, interfaceSize = InterfaceSize.MEDIUM, sizePercent = 133,
    )
    fun entry(name: String, phone: Boolean = false, content: @Composable () -> Unit) =
        GalleryEntry("switcher", name, configs = if (phone) switcherConfigs + "phone-portrait" else switcherConfigs, content = content)
    fun minutesAgo(m: Int) = SystemClock.elapsedRealtime() - m * 60_000L
    listOf(
        entry("button-carplay") { Scene(Engine.CARPLAY, SwitcherStatus.OK) },
        entry("button-android-auto") { Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK) },
        // Fork: the stereo reported the outside temperature, so the button shows it in an open square.
        entry("button-android-auto-temp") { Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, temp = "41℉") },
        entry("button-android-auto-temp-cold") { Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, temp = "-12℉") },
        // Before the session knows its phone: CarLink's own mark, amber while it reconnects.
        entry("button-reconnecting") { Scene(null, SwitcherStatus.WARN) },
        entry("button-stopped") { Scene(Engine.ANDROID_AUTO, SwitcherStatus.ERR) },
        entry("panel", phone = true) {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(since = since))
        },
        // Fork: OpenRadioFM is playing, so the button is the radio bar (top centre, as in the driver's prototype).
        entry("bar-radio") {
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = galleryNowPlaying)
        },
        // Fork: between songs (no artist or title): the station, its frequency and the temperature stay up.
        entry("bar-radio-between-songs") {
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = com.carlink.app.ui.switcher.NowPlaying(
                frequency = "96.1", station = "The Rock", radioText = "96.1 THE ROCK", signal = 3))
        },
        // Fork: the bar tapped at the top: the panel opens under it.
        entry("bar-radio-panel") {
            val since = remember { minutesAgo(7) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = galleryNowPlaying,
                panel = ui(since = since).copy(nowPlaying = galleryNowPlaying, outsideTemp = "31℉", recentSongs = galleryRecent, radioApp = true))
        },
        // Fork: Spotify (or iHeartRadio) playing on the phone: the bar shows its song and the app, no signal.
        entry("bar-phone") {
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = galleryPhonePlaying)
        },
        // Fork: the phone's bar tapped: its song, app and album, with previous / play-pause / next and no presets.
        entry("bar-phone-panel") {
            val since = remember { minutesAgo(7) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = galleryPhonePlaying,
                panel = ui(since = since).copy(nowPlaying = galleryPhonePlaying, outsideTemp = "31℉", recentSongs = galleryRecent, radioApp = true))
        },
        // Fork: the bar where the disc rested (right, a third down): too little room under it, so the panel keeps its height.
        entry("bar-radio-panel-right") {
            val since = remember { minutesAgo(7) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.RIGHT, temp = "31℉", bar = galleryNowPlaying,
                panel = ui(since = since).copy(nowPlaying = galleryNowPlaying, outsideTemp = "31℉"))
        },
        // Fork: the bar's clock tapped: the weather screen (sample NWS answers for Milwaukee).
        entry("bar-weather") {
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = galleryNowPlaying, extra = { _, _, _ ->
                // The radar sample: the OpenStreetMap map around a Wisconsin spot at the default zoom (dry that day).
                com.carlink.app.ui.switcher.WeatherOverlay(galleryWeather(), "3:40 PM", onClose = {}, onHome = {},
                    radarZoom = com.carlink.app.ui.switcher.RadarZoom("235 miles across", onIn = {}, onOut = {})) { m ->
                    val frames = remember {
                        listOf(com.carlink.app.switcher.RadarFrame(javaClass.getResourceAsStream("/weather/radar_sample.png")!!.use {
                            android.graphics.BitmapFactory.decodeStream(it)
                        }, "3:38 PM"))
                    }
                    com.carlink.app.ui.switcher.RadarLoop(frames, false, m)
                }
            })
        },
        entry("bar-weather-loading") {
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.TOP, temp = "31℉", bar = galleryNowPlaying, extra = { _, _, _ ->
                com.carlink.app.ui.switcher.WeatherOverlay(com.carlink.app.switcher.WeatherUi.Locating, null, onClose = {}) {}
            })
        },
        // Fork: OpenRadioFM is playing, so the panel shows the now-playing section above the dock.
        entry("panel-now-playing", phone = true) {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(since = since).copy(
                nowPlaying = com.carlink.app.ui.switcher.NowPlaying(
                    frequency = "102.9", band = "FM", station = "The Hog",
                    artist = "Candlebox", song = "Far Behind", signal = 4, playing = true),
                outsideTemp = "41℉"))
        },
        entry("panel-left") {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, At.LEFT, panel = ui(since = since))
        },
        // Wired Android Auto, no other phone: no Switch phone row.
        entry("panel-android-auto-usb") {
            val since = remember { minutesAgo(8) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.RIGHT_LOW, panel = ui(since = since).copy(
                link = connected.copy(engine = Engine.ANDROID_AUTO, phoneName = "Pixel 9", transport = Transport.USB, path = null),
                otherPhones = emptyList(), dimmer = 2))
        },
        // Fork: OpenRadioFM installed, so the dock has a Radio tile.
        entry("panel-radio") {
            val since = remember { minutesAgo(8) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.RIGHT_LOW, panel = ui(since = since).copy(
                link = connected.copy(engine = Engine.ANDROID_AUTO, phoneName = "Pixel 9", path = null),
                otherPhones = emptyList(), radioApp = true))
        },
        // Fork: the stereo reported the outside temperature, so the Radio row also shows it.
        entry("panel-outside-temp") {
            val since = remember { minutesAgo(8) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, At.RIGHT_LOW, panel = ui(since = since).copy(
                link = connected.copy(engine = Engine.ANDROID_AUTO, phoneName = "Pixel 9", path = null),
                otherPhones = emptyList(), radioApp = true, outsideTemp = "41℉"))
        },
        entry("panel-several-phones") {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(since = since).copy(otherPhones = listOf(pixel.copy(name = "Pixel 9"),
                iphone.copy(address = "AA:BB:CC:00:00:09", name = "Work iPhone"))))
        },
        entry("panel-phones") {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(SwitcherPage.PHONES, since).copy(otherPhones = listOf(
                pixel.copy(name = "Pixel 9"), iphone.copy(address = "AA:BB:CC:00:00:09", name = "Work iPhone"))))
        },
        entry("switch-confirm") {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(SwitcherPage.CONFIRM_SWITCH, since).copy(confirmPhone = pixel.copy(name = "Pixel 9")))
        },
        entry("disconnect-confirm") {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(SwitcherPage.CONFIRM_DISCONNECT, since))
        },
        entry("picture-size", phone = true) {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(SwitcherPage.SIZE, since).copy(interfaceSize = InterfaceSize.CUSTOM))
        },
        entry("picture-size-pending", phone = true) {
            val since = remember { minutesAgo(42) }
            Scene(Engine.CARPLAY, SwitcherStatus.OK, panel = ui(SwitcherPage.SIZE, since).copy(interfaceSize = InterfaceSize.CUSTOM,
                sizePercent = 95, sizePending = true))
        },
        // Android Auto held upright on a tablet stops growing at Medium.
        entry("picture-size-upright") {
            val since = remember { minutesAgo(3) }
            Scene(Engine.ANDROID_AUTO, SwitcherStatus.OK, panel = ui(SwitcherPage.SIZE, since).copy(
                link = connected.copy(engine = Engine.ANDROID_AUTO, phoneName = "Pixel 9"), sizePercent = 100,
                sizesThatGrow = listOf(InterfaceSize.SMALL, InterfaceSize.MEDIUM)))
        },
        entry("reconnecting") {
            Scene(Engine.CARPLAY, SwitcherStatus.WARN, panel = ui(since = 0).copy(connectedSince = null, reconnecting = true,
                link = connected.copy(stage = LinkStage.CONNECTING, step = 3, stepMillis = mapOf(1 to 800L, 2 to 1_400L),
                    notice = LinkNotice(LinkNoticeKind.SLOW))))
        },
        entry("stopped") {
            Scene(Engine.CARPLAY, SwitcherStatus.ERR, panel = ui(since = 0).copy(connectedSince = null,
                link = connected.copy(stage = LinkStage.FAILED, step = 4, problem = LinkProblem.LINK_TOO_WEAK)))
        },
        entry("switch-prompt", phone = true) {
            val deadline = remember { SystemClock.uptimeMillis() + 18_600 }
            Scene(Engine.CARPLAY, SwitcherStatus.LIVE) { anchor, button, insets ->
                PromptAt(anchor, button, insets) {
                    SwitchPromptCard("Ayush’s S25 Ultra", Engine.ANDROID_AUTO, Engine.CARPLAY, Transport.USB, deadline, 30_000, {}, {})
                }
            }
        },
    )
}

/**
 * A frame: the stand-in picture, the button where the device would rest it ([at], right-hand
 * drive off), and [panel] opened beside it (or [extra] for the prompt).
 */
@Composable
private fun Scene(engine: Engine?, status: SwitcherStatus, at: At = At.RIGHT, panel: SwitcherUi? = null, temp: String? = null,
                  bar: com.carlink.app.ui.switcher.NowPlaying? = null,
                  extra: (@Composable (Spot, Int, SafeInsets) -> Unit)? = null) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        FakeProjection()
        val density = LocalDensity.current
        val w = constraints.maxWidth
        val h = constraints.maxHeight
        val unit = density.density
        val edge = (ButtonGeometry.EDGE_DP * unit).toInt()
        // Fork: the radio bar, sized as the controller sizes it.
        val bw = if (bar != null) (ButtonGeometry.BAR_WIDTH_DP * unit).toInt().coerceAtMost(w - 2 * edge) else (ButtonGeometry.TOUCH_DP * unit).toInt()
        val bh = if (bar != null) (ButtonGeometry.BAR_HEIGHT_DP * unit).toInt() else bw
        val geometry = ButtonGeometry(w, h, bw, edge, rightHandDrive = false, height = bh, topFlush = bar != null)
        val spot = geometry.fromFraction(at.fx, at.fy)
        Box(Modifier.offset { IntOffset(spot.x, spot.y) }.size(with(density) { geometry.button.toDp() }, with(density) { geometry.height.toDp() })) {
            if (bar != null) com.carlink.app.ui.switcher.SwitcherBar(bar, com.carlink.app.ui.switcher.barTemperature(temp),
                status, active = panel != null)
            else SwitcherButton(engine, status, active = panel != null || extra != null, outsideTemp = temp)
        }
        if (panel != null) SwitcherOverlay(panel, GallerySwitcherActions, spot, geometry.button, SafeInsets(), onOutside = {},
            buttonHeightPx = geometry.height)
        extra?.invoke(spot, geometry.button, SafeInsets())
    }
}

/** The prompt's own card-sized window, placed as the device places it. */
@Composable
private fun PromptAt(anchor: Spot, button: Int, insets: SafeInsets, content: @Composable () -> Unit) {
    androidx.compose.ui.layout.Layout(content, Modifier.fillMaxSize()) { measurables, constraints ->
        val gap = 16.dp.roundToPx()
        val card = measurables.first().measure(constraints.copy(minWidth = 0, minHeight = 0))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val spot = com.carlink.app.switcher.panelSpot(anchor, button, card.width, card.height, constraints.maxWidth,
                constraints.maxHeight, insets, gap)
            card.place(spot.x, spot.y)
        }
    }
}

/** A map-like stand-in for the phone's picture (not CarPlay's or Android Auto's UI), in the theme's day or night look. */
@Composable
private fun FakeProjection() {
    val dark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val bg = if (dark) Color(0xFF1B2026) else Color(0xFFE9ECEF)
    val road = if (dark) Color(0xFF3A4350) else Color.White
    val minor = if (dark) Color(0xFF2A313A) else Color(0xFFF6F7F8)
    val route = if (dark) Color(0xFF4C8DFF) else Color(0xFF2F6BFF)
    Canvas(Modifier.fillMaxSize()) {
        drawRect(bg)
        val w = size.width
        val h = size.height
        val thin = 10f * w / 1440f
        listOf(0.17f, 0.64f).forEach { drawLine(minor, Offset(0f, h * it), Offset(w, h * it), thin) }
        listOf(0.21f, 0.53f, 0.82f).forEach { drawLine(minor, Offset(w * it, 0f), Offset(w * it, h), thin) }
        val main = Path().apply { moveTo(0f, h * 0.44f); cubicTo(w * 0.25f, h * 0.41f, w * 0.44f, h * 0.52f, w, h * 0.47f) }
        drawPath(main, road, style = Stroke(22f * w / 1440f, cap = StrokeCap.Round))
        val cross = Path().apply { moveTo(w * 0.39f, h); cubicTo(w * 0.42f, h * 0.69f, w * 0.49f, h * 0.37f, w * 0.44f, 0f) }
        drawPath(cross, road, style = Stroke(22f * w / 1440f, cap = StrokeCap.Round))
        val path = Path().apply {
            moveTo(w * 0.42f, h); cubicTo(w * 0.44f, h * 0.74f, w * 0.46f, h * 0.58f, w * 0.63f, h * 0.49f)
            cubicTo(w * 0.75f, h * 0.47f, w * 0.87f, h * 0.47f, w, h * 0.46f)
        }
        drawPath(path, route, style = Stroke(12f * w / 1440f, cap = StrokeCap.Round))
        drawCircle(route, 18f * w / 1440f, Offset(w * 0.444f, h * 0.79f))
        drawCircle(Color.White, 18f * w / 1440f, Offset(w * 0.444f, h * 0.79f), style = Stroke(5f * w / 1440f))
    }
}
