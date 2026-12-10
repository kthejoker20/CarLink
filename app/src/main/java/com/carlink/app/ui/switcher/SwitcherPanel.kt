package com.carlink.app.ui.switcher

import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carlink.app.R
import com.carlink.app.switcher.SafeInsets
import com.carlink.app.switcher.Spot
import com.carlink.app.switcher.panelSpot
import com.carlink.app.ui.components.engineName
import com.carlink.app.ui.components.isolate
import com.carlink.app.ui.components.phoneIcon
import com.carlink.app.ui.components.rememberElapsedMillis
import com.carlink.app.ui.flow.ButtonStyle
import com.carlink.app.ui.flow.FlowButton
import com.carlink.app.ui.flow.FlowMaterial
import com.carlink.app.ui.flow.FlowSegmented
import com.carlink.app.ui.flow.Hairline
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowFocus
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText
import com.carlink.app.ui.flow.flowTitle
import com.carlink.app.ui.home.DockCellBody
import com.carlink.app.ui.home.KvRow
import com.carlink.app.ui.home.NoticeBox
import com.carlink.app.ui.home.PanelHeader
import com.carlink.app.ui.home.PanelRow
import com.carlink.app.ui.home.StepRows
import com.carlink.app.ui.home.SwitchMini
import com.carlink.app.ui.home.failureCopy
import com.carlink.app.ui.home.noticeIcon
import com.carlink.app.ui.home.noticeText
import com.carlink.app.ui.home.pathLabel
import com.carlink.app.ui.settings.interfaceSizeLabel
import com.carlink.app.ui.theme.LocalLiteRendering
import com.carlink.core.core.Engine
import com.carlink.core.core.LinkStage
import com.carlink.core.core.LinkState
import com.carlink.core.core.PhoneKind
import com.carlink.core.core.Transport
import com.carlink.core.detect.PairedPhone
import com.carlink.core.settings.InterfaceSize
import kotlinx.coroutines.delay

/*
 * The floating switcher's panel, built from Home's own Flow Pro parts (ui/home/HomeFlowUi.kt): the
 * "This connection" panel, the Switch phone row, Home's dock cells in small and its live steps.
 * One level and no scrolling, except the Picture size page and the phone list (board:
 * /DATA/carlink-ui-floating-button-concept.png). SwitcherController puts it in an overlay window.
 */

/** The panel's pages: the main one, the phone list (several other phones), Picture size, and the in-place confirmations. */
enum class SwitcherPage { MAIN, PHONES, SIZE, CONFIRM_SWITCH, CONFIRM_DISCONNECT }

/** Everything the panel shows; built by SwitcherController, faked by the gallery. */
@Immutable
data class SwitcherUi(
    /** The session as Home sees it ([com.carlink.core.connection.toLinkState]): stage, engine, phone, steps, notice, problem. */
    val link: LinkState,
    /** elapsedRealtime when the picture came; null before. */
    val connectedSince: Long? = null,
    /** The session had its picture before and is getting it back (a reconnect, not a first start). */
    val reconnecting: Boolean = false,
    /** Paired phones of a known kind other than the one projecting. */
    val otherPhones: List<PairedPhone> = emptyList(),
    /** UI only: the kinds of phone plugged in by USB, for "USB cable" under a phone. */
    val usbKinds: Set<PhoneKind> = emptySet(),
    val interfaceSize: InterfaceSize = InterfaceSize.MEDIUM,
    /** Sizes that would show larger right now; null = all (Android Auto upright on a tablet stops at Medium). */
    val sizesThatGrow: List<InterfaceSize>? = null,
    /** The picture's size as a percent (100 % = Small): Smaller and Larger step from it. */
    val sizePercent: Int = 100,
    val sizeRange: IntRange = 50..200,
    /** A size was saved that the running session could not take live: the size page offers to reconnect. */
    val sizePending: Boolean = false,
    /** The screen dimmer's step (0 = off), an index into switcher/ScreenDimmer.ALPHAS. */
    val dimmer: Int = 0,
    val page: SwitcherPage = SwitcherPage.MAIN,
    /** The phone [SwitcherPage.CONFIRM_SWITCH] asks about. */
    val confirmPhone: PairedPhone? = null,
    /** Opened from the steering wheel: the first row takes the focus. */
    val wheel: Boolean = false,
    /** Fork: OpenRadioFM is installed, so the dock offers a Radio tile that opens it. */
    val radioApp: Boolean = false,
    /** Fork: the car's outside temperature from the stereo's CAN box (like "41℉"); null before the first reading. */
    val outsideTemp: String? = null,
    /** Fork: what OpenRadioFM is playing right now (station, song, signal), broadcast to the panel; null when it is not. */
    val nowPlaying: NowPlaying? = null,
    /** Fork: the song's cover art, loaded from the Deezer URL OpenRadioFM sent; null until it arrives. */
    val nowPlayingCover: ImageBitmap? = null,
    /** Fork: the last songs heard, radio and phone, newest first (at most five); shown on the panel's right. */
    val recentSongs: List<RecentSong> = emptyList(),
)

/** Fork: a song heard earlier: its title and artist, where it played ("96.1 The Rock", "Spotify"), when, and its cover. */
data class RecentSong(
    val artist: String,
    val title: String,
    val source: String,
    val at: Long,
    val cover: ImageBitmap? = null,
)

/**
 * Fork: a snapshot of what OpenRadioFM is playing, for the floating panel's radio section. The
 * cover is carried separately ([SwitcherUi.nowPlayingCover]) because it loads from a URL.
 */
data class NowPlaying(
    val frequency: String = "",
    val band: String = "FM",
    val station: String = "",
    val radioText: String = "",
    val artist: String = "",
    val song: String = "",
    /** 0-5 bars. */
    val signal: Int = 0,
    val playing: Boolean = true,
    /** The tuned frequency in kHz, to light its preset tile; 0 when unknown. */
    val frequencyKhz: Int = 0,
    /** The playing band's saved presets, in slot order; empty from an OpenRadioFM that does not send them. */
    val presets: List<RadioPreset> = emptyList(),
    /** Fork: the phone's app over Android Auto ("Spotify", "iHeartRadio"); "" for OpenRadioFM. */
    val source: String = "",
    /** Fork: the phone song's album, when the phone sends one. */
    val album: String = "",
) {
    /** The song comes from the phone (Android Auto), not from the stereo's radio. */
    val fromPhone: Boolean get() = source.isNotEmpty()

    /** The station's name, or "" when it is only the frequency again ("96.1", "96-1"). */
    val stationName: String get() = station.trim().takeUnless { s ->
        s.replace(Regex("[^0-9]"), "").let { it.isNotEmpty() && it == frequency.replace(Regex("[^0-9]"), "") } &&
            s.none { it.isLetter() }
    } ?: ""

    /** The headline line: "Artist — Song" when a song is known, else the station, else the frequency. */
    val headline: String get() = when {
        artist.isNotBlank() && song.isNotBlank() -> "$artist — $song"
        song.isNotBlank() -> song
        fromPhone -> album.ifBlank { source }
        stationName.isNotBlank() -> stationName
        radioText.isNotBlank() -> radioText
        else -> frequency
    }

    /** The small line under the headline: the frequency and station (the station only when the headline is not already it). */
    val subline: String get() = if (fromPhone) source.takeIf { it != headline }.orEmpty()
        else listOf(frequency, stationName).filter { it.isNotBlank() && it != headline }.joinToString("  ")
}

/** Fork: one of OpenRadioFM's saved presets: its frequency and the station's name ("" when it has none). */
data class RadioPreset(val frequencyKhz: Int, val name: String = "") {
    /** "96.1" for FM, "1010" for AM (kHz below 30 MHz). */
    val frequency: String get() =
        if (frequencyKhz < 30_000) "$frequencyKhz" else String.format(java.util.Locale.US, "%.1f", frequencyKhz / 1000.0)
    /** The tile's big line: the station's name, else its frequency. */
    val label: String get() = displayName.ifBlank { frequency }
    /** The station's name, or "" when it has none or it is only the frequency again ("94.1"). */
    val displayName: String get() = name.trim().takeUnless { it.isBlank() || it.toDoubleOrNull() != null } ?: ""
}

/** What the panel can do; SwitcherController implements it. */
interface SwitcherActions {
    fun showPage(page: SwitcherPage) {}
    fun askSwitch(phone: PairedPhone) {}
    fun switchTo(phone: PairedPhone) {}
    fun setDimmer(level: Int) {}
    fun setInterfaceSize(size: InterfaceSize) {}
    /** Smaller / Larger: [percent] (100 % = Small) as Settings' Custom size, applied live where the session can. */
    fun setSizePercent(percent: Int) {}
    /** Reconnects so a saved size the session could not take live is used. */
    fun reconnectForSize() {}
    fun openStereoLauncher() {}
    /** Fork: opens OpenRadioFM; the stereo's CarLink icon brings the picture back. */
    fun openRadio() {}
    /** Fork: radio controls sent to OpenRadioFM while it plays under the projection. */
    fun radioSeekDown() {}
    fun radioSeekUp() {}
    fun radioPrevPreset() {}
    fun radioNextPreset() {}
    fun radioPlayPause() {}
    /** Fork: the radio panel's Close. */
    fun dismiss() {}
    /** Fork: a preset tile: tune OpenRadioFM to [frequencyKhz]. */
    fun radioTune(frequencyKhz: Int) {}
    fun openHome() {}
    fun retry() {}
    fun disconnect() {}
}

/** The button's one dot: connected, a question waiting (switch prompt), reconnecting, or stopped. */
enum class SwitcherStatus { OK, LIVE, WARN, ERR }

/** What the main page shows for the session. */
enum class SwitcherBody { SESSION, STEPS, PROBLEM }

/** The Switch phone row: none (no other phone), the one other phone with Switch, or a row that opens the list. */
enum class SwitchRow { NONE, ONE, LIST }

data class SwitcherContent(val status: SwitcherStatus, val body: SwitcherBody, val switchRow: SwitchRow)

/** The panel's and the button's content for [link]. Pure, so every state is unit-tested. */
fun switcherContent(link: LinkState, otherPhones: Int, prompting: Boolean = false): SwitcherContent {
    val body = when (link.stage) {
        LinkStage.CONNECTED -> SwitcherBody.SESSION
        LinkStage.FAILED -> SwitcherBody.PROBLEM
        else -> SwitcherBody.STEPS
    }
    val status = when {
        prompting -> SwitcherStatus.LIVE
        body == SwitcherBody.SESSION -> SwitcherStatus.OK
        body == SwitcherBody.PROBLEM -> SwitcherStatus.ERR
        else -> SwitcherStatus.WARN
    }
    // Only beside a running picture: while it reconnects or stopped, the steps and the problem need the room.
    val row = when {
        body != SwitcherBody.SESSION || otherPhones == 0 -> SwitchRow.NONE
        otherPhones == 1 -> SwitchRow.ONE
        else -> SwitchRow.LIST
    }
    return SwitcherContent(status, body, row)
}

/** The panel's width: Home's panel, a little wider for the size page's four sizes in one row. */
@Composable
internal fun switcherPanelWidth(page: SwitcherPage): Dp = flowSizes.panelWidth * (if (page == SwitcherPage.SIZE) 1.16f else 1.04f)

/** The card itself: Home's panel surface (hairline, a soft shadow unless lite) holding [ui]'s page. */
@Composable
fun SwitcherPanel(ui: SwitcherUi, actions: SwitcherActions, modifier: Modifier = Modifier) {
    FlowMaterial {
        val content = switcherContent(ui.link, ui.otherPhones.size)
        // Fork: while OpenRadioFM plays, the session's page is the radio panel of the driver's prototype.
        val radio = ui.page == SwitcherPage.MAIN && content.body == SwitcherBody.SESSION && ui.nowPlaying != null
        SwitcherCard(modifier.width(if (radio) (if (ui.recentSongs.isNotEmpty()) RADIO_PANEL_WIDTH_RECENT else RADIO_PANEL_WIDTH) * rk()
            else switcherPanelWidth(ui.page))) {
            InitialFocus(ui.wheel, ui.page)
            when (ui.page) {
                SwitcherPage.MAIN -> when (content.body) {
                    SwitcherBody.SESSION -> if (radio) RadioPage(ui, ui.nowPlaying!!, actions) else SessionPage(ui, content, actions)
                    SwitcherBody.STEPS -> StepsPage(ui, actions)
                    SwitcherBody.PROBLEM -> ProblemPage(ui, actions)
                }
                SwitcherPage.PHONES -> PhonesPage(ui, actions)
                SwitcherPage.SIZE -> SizePage(ui, actions)
                SwitcherPage.CONFIRM_SWITCH -> ui.confirmPhone?.let { phone ->
                    val current = ui.link.engine?.let { engineName(it) }.orEmpty()
                    val next = phone.kind.engine?.let { engineName(it) }.orEmpty()
                    Ask(null, stringResource(R.string.carlink_home_switch_title, isolate(phone.name)),
                        stringResource(R.string.carlink_switcher_switch_body, current, next, isolate(phone.name)))
                    Buttons(stringResource(R.string.carlink_home_switch_action) to { actions.switchTo(phone) },
                        stringResource(R.string.carlink_home_cancel) to { actions.showPage(SwitcherPage.MAIN) })
                }
                SwitcherPage.CONFIRM_DISCONNECT -> {
                    Ask(null, stringResource(R.string.carlink_switcher_disconnect_title,
                        ui.link.phoneName?.let(::isolate) ?: ui.link.engine?.let { engineName(it) }.orEmpty()),
                        stringResource(R.string.carlink_switcher_disconnect_body))
                    // Cancel takes the wheel's focus: ending the drive's navigation is never one press away.
                    Buttons(stringResource(R.string.carlink_home_disconnect) to actions::disconnect,
                        stringResource(R.string.carlink_home_cancel) to { actions.showPage(SwitcherPage.MAIN) }, focusSecond = true)
                }
            }
        }
    }
}

/**
 * The open panel in its full-screen, fully transparent window: the card beside the button at
 * [anchor] (placed by [panelSpot], the same rule the gallery uses), and everywhere else a catcher
 * whose tap only closes the panel, so it never also presses the phone's picture. No dimming.
 */
@Composable
fun SwitcherOverlay(ui: SwitcherUi, actions: SwitcherActions, anchor: Spot, buttonPx: Int, insets: SafeInsets, onOutside: () -> Unit,
                    buttonHeightPx: Int = buttonPx) {
    val noRipple = remember { MutableInteractionSource() }
    Layout(
        content = {
            // Taps on the card's own surface stay on the card.
            SwitcherPanel(ui, actions, Modifier.pointerInput(Unit) { detectTapGestures {} })
        },
        modifier = Modifier.fillMaxSize().clickable(noRipple, indication = null, onClick = onOutside),
    ) { measurables, constraints ->
        val gap = 16.dp.roundToPx()
        var maxHeight = constraints.maxHeight - insets.top - insets.bottom - 2 * gap
        if (com.carlink.app.switcher.isBar(buttonPx, buttonHeightPx)) {
            // Fork: under (or over) the radio bar, not covering it, when that leaves the card most of the screen;
            // otherwise the card keeps its full height and may cover part of the bar (a tap there closes it).
            val room = maxOf(com.carlink.app.switcher.barRoomBelow(anchor, buttonHeightPx, constraints.maxHeight, insets),
                com.carlink.app.switcher.barRoomAbove(anchor, insets)) - 2 * gap
            if (room >= maxHeight * 0.6f) maxHeight = minOf(maxHeight, room)
        }
        val card = measurables.first().measure(Constraints(maxWidth = (constraints.maxWidth - 2 * gap).coerceAtLeast(0),
            maxHeight = maxHeight.coerceAtLeast(0)))
        layout(constraints.maxWidth, constraints.maxHeight) {
            val spot = panelSpot(anchor, buttonPx, card.width, card.height, constraints.maxWidth, constraints.maxHeight, insets, gap,
                buttonHeight = buttonHeightPx)
            card.place(spot.x, spot.y)
        }
    }
}

/** The card's surface. [content] that does not fit (a short phone in landscape) scrolls rather than being cut. */
@Composable
internal fun SwitcherCard(modifier: Modifier, content: @Composable ColumnScope.() -> Unit) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape(s.panelRadius)
    Column(
        modifier
            .then(if (LocalLiteRendering.current) Modifier else Modifier.shadow(18.dp, shape, clip = false, ambientColor = Color.Black,
                spotColor = Color.Black))
            .background(c.panel, shape).border(1.dp, c.line, shape)
            .focusGroup()
            .verticalScroll(rememberScrollState())
            .padding(start = s.gap * 1.1f, end = s.gap * 1.1f, top = s.gap * 1.1f, bottom = s.gap * 0.9f),
        content = content,
    )
}

/**
 * Opened from the wheel (or after a page change made with it): the page's first stop takes the
 * focus, so the knob starts at the top. A touch-opened panel shows no ring.
 */
@Composable
private fun InitialFocus(wheel: Boolean, page: SwitcherPage) {
    val focus = LocalFocusManager.current
    LaunchedEffect(wheel, page) {
        if (!wheel) return@LaunchedEffect
        // One frame for the page to be placed.
        delay(16)
        focus.clearFocus()
        focus.moveFocus(FocusDirection.Next)
    }
}

// --- Main page: the session ------------------------------------------------------------------

@Composable
private fun ColumnScope.SessionPage(ui: SwitcherUi, content: SwitcherContent, actions: SwitcherActions) {
    val s = flowSizes
    val link = ui.link
    val elapsed by rememberElapsedMillis(ui.connectedSince)
    val minutes = (elapsed / 60_000).toInt()
    val since = ui.connectedSince?.let { pluralStringResource(R.plurals.carlink_home_connection_minutes, minutes, minutes) }
    PanelHeader(stringResource(R.string.carlink_home_connection_title), since)
    KvRow(R.string.carlink_home_kv_phone, link.phoneName?.let(::isolate) ?: "", first = true)
    KvRow(R.string.carlink_home_kv_running, link.engine?.let { engineName(it) } ?: "")
    sessionPath(link)?.let { KvRow(R.string.carlink_home_kv_path, it) }
    when (content.switchRow) {
        SwitchRow.NONE -> Unit
        SwitchRow.ONE -> {
            val phone = ui.otherPhones.first()
            Text(stringResource(R.string.carlink_home_switch_phone_heading), style = flowText(s.label), color = flowColors.dim,
                modifier = Modifier.padding(start = 8.dp, top = s.gap * 0.6f, bottom = 2.dp))
            PanelRow(phoneIcon(phone.kind), isolate(phone.name), phoneSub(phone, ui), { actions.askSwitch(phone) }, first = true) {
                SwitchMini()
            }
        }
        SwitchRow.LIST -> PanelRow(R.drawable.carlink_ic_sync, stringResource(R.string.carlink_home_switch_phone_heading),
            pluralStringResource(R.plurals.carlink_switcher_phones, ui.otherPhones.size, ui.otherPhones.size),
            { actions.showPage(SwitcherPage.PHONES) })
    }
    Spacer(Modifier.height(s.gap * 0.5f))
    Hairline()
    Spacer(Modifier.height(s.gap * 0.6f))
    // Fork: of the dock, only CarLink itself (the driver asked for the rest to go), beside Disconnect.
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(s.gap * 0.6f),
        verticalAlignment = Alignment.CenterVertically) {
        Tile(Modifier.weight(1f), actions::openHome) {
            DockCellBody(R.drawable.carlink_ic_home, stringResource(R.string.app_name),
                stringResource(R.string.carlink_switcher_open), false, Modifier.padding(horizontal = 14.dp))
        }
        FlowButton(stringResource(R.string.carlink_home_disconnect), ButtonStyle.GHOST, { actions.showPage(SwitcherPage.CONFIRM_DISCONNECT) },
            Modifier.weight(1f).fillMaxHeight(), compact = true, sidePadding = 8.dp)
    }
}

/** "USB cable", "Wi-Fi Direct"…: the running session's own path. */
@Composable
private fun sessionPath(link: LinkState): String? = when (link.transport) {
    Transport.USB -> stringResource(R.string.carlink_transport_usb_cable)
    Transport.WIRELESS -> pathLabel(link.path)
    null -> null
}

/** "Android · USB cable" when that kind is plugged in, else "Android · Wireless". */
@Composable
private fun phoneSub(phone: PairedPhone, ui: SwitcherUi): String {
    val kind = stringResource(if (phone.kind == PhoneKind.IPHONE) R.string.carlink_home_kind_iphone else R.string.carlink_home_kind_android_short)
    // A wired session's own phone is the plugged-in one of its kind.
    val own = if (ui.link.transport == Transport.USB) (if (ui.link.engine == Engine.CARPLAY) PhoneKind.IPHONE else PhoneKind.ANDROID) else null
    val plugged = phone.kind in ui.usbKinds && phone.kind != own
    return "$kind · ${stringResource(if (plugged) R.string.carlink_transport_usb_cable else R.string.carlink_transport_wireless)}"
}

/**
 * Fork: one line of text that, when it is too long for its room, slides slowly to its end, rests,
 * and slides back (the driver asked for long artist and song names to scroll); a short one stays still.
 */
@Composable
internal fun ScrollingText(text: String, style: androidx.compose.ui.text.TextStyle, color: Color, modifier: Modifier = Modifier) {
    val scroll = rememberScrollState()
    LaunchedEffect(text, scroll.maxValue) {
        scroll.scrollTo(0)
        val distance = scroll.maxValue
        if (distance <= 0) return@LaunchedEffect
        // About 40 px a second: readable at a glance, never a flicker.
        val millis = (distance * 25).coerceIn(1_500, 12_000)
        while (true) {
            delay(2_500)
            scroll.animateScrollTo(distance, androidx.compose.animation.core.tween(millis, easing = androidx.compose.animation.core.LinearEasing))
            delay(2_000)
            scroll.animateScrollTo(0, androidx.compose.animation.core.tween(millis, easing = androidx.compose.animation.core.LinearEasing))
        }
    }
    Text(text, style = style, color = color, maxLines = 1, softWrap = false,
        modifier = modifier.fillMaxWidth().horizontalScroll(scroll, enabled = false))
}

// --- Fork: the radio panel (the driver's prototype) --------------------------------------------

/** The radio panel's width: wide enough for the big cover beside the song, and six presets in a row. */
private val RADIO_PANEL_WIDTH = 880.dp

/** Fork: with the recent songs on its right, the panel takes nearly the stereo's whole width. */
private val RADIO_PANEL_WIDTH_RECENT = 1120.dp

/** Fork: the recent songs' column. */
private val RECENT_WIDTH = 290.dp

/** The driver asked for the open radio panel at about 60 % of the stereo's screen: everything in it 1.25× the first size. */
private const val RADIO_SCALE = 1.25f

/** The radio panel's sizes are the car's × [RADIO_SCALE]; a handheld scales them by its smaller touch target. */
@Composable
private fun rk(): Float = flowSizes.button / 96.dp * RADIO_SCALE

/** The signal's lit bars: green, as the driver asked, a shade deeper on the light surface. */
@Composable
internal fun signalGreen(): Color = if (flowColors.dark) Color(0xFF34C759) else Color(0xFF1E9E4A)

/**
 * The panel while OpenRadioFM plays, laid out as the driver's prototype: Open CarLink (and Switch
 * phone when there is another) with Close on top; the big cover beside the artist, song, station,
 * signal and round transport buttons; then the saved stations in one row of six that swipes sideways.
 */
@Composable
private fun ColumnScope.RadioPage(ui: SwitcherUi, np: NowPlaying, actions: SwitcherActions) {
    val c = flowColors
    val s = flowSizes
    // Top row.
    Row(Modifier.fillMaxWidth().padding(bottom = (s.gap * RADIO_SCALE)), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy((s.gap * RADIO_SCALE) * 0.6f)) {
        Pill(R.drawable.carlink_ic_home, stringResource(R.string.carlink_switcher_radio_open_carlink), actions::openHome, primary = true)
        // Fork: back to OpenRadioFM itself (the driver asked), whatever is playing.
        if (ui.radioApp) Pill(R.drawable.carlink_ic_radio, stringResource(R.string.carlink_switcher_radio_open_radio), actions::openRadio)
        if (ui.otherPhones.isNotEmpty()) {
            Pill(R.drawable.carlink_ic_sync, stringResource(R.string.carlink_home_switch_action), {
                if (ui.otherPhones.size == 1) actions.askSwitch(ui.otherPhones.first()) else actions.showPage(SwitcherPage.PHONES)
            })
        }
        Spacer(Modifier.weight(1f))
        val shape = RoundedCornerShape((s.radius * RADIO_SCALE))
        Box(Modifier.size((s.button * RADIO_SCALE) * 0.62f).clip(shape).background(c.hi, shape).border(1.dp, c.line, shape).flowFocus(shape)
                .clickable(role = Role.Button, onClickLabel = stringResource(R.string.carlink_switcher_radio_close), onClick = actions::dismiss),
            contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.carlink_ic_close), stringResource(R.string.carlink_switcher_radio_close), Modifier.size((s.icon * RADIO_SCALE)), tint = c.dim)
        }
    }
    // The song.
    Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
        val art = (250.dp * rk())
        Box(Modifier.size(art).shadow((10.dp * rk()), RoundedCornerShape((26.dp * rk()))).clip(RoundedCornerShape((26.dp * rk()))).background(c.hi),
            contentAlignment = Alignment.Center) {
            val cover = ui.nowPlayingCover
            if (cover != null) Image(cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
            else Icon(painterResource(if (np.fromPhone) R.drawable.carlink_ic_play_arrow else R.drawable.carlink_ic_radio), null,
                Modifier.size(art * 0.4f), tint = c.dim)
        }
        Spacer(Modifier.width((s.gap * RADIO_SCALE) * 1.3f))
        Column(Modifier.weight(1f).fillMaxHeight()) {
            val known = np.artist.isNotBlank() && np.song.isNotBlank()
            ScrollingText(if (known) np.artist else np.headline, flowText((38 * rk()).sp).copy(fontWeight = FontWeight.ExtraBold), c.fg)
            if (known) ScrollingText(np.song, flowText((30 * rk()).sp).copy(fontWeight = FontWeight.SemiBold), c.fg, Modifier.padding(top = (6.dp * rk())))
            // The phone's app (and album) where the radio shows its frequency and station.
            val station = if (np.fromPhone) listOf(np.source, np.album).filter { it.isNotBlank() && it != np.headline }.joinToString(" · ")
                else listOf(np.frequency, np.stationName).filter { it.isNotBlank() && it != np.headline && (known || it != np.artist) }
                .joinToString(" ")
            if (station.isNotBlank()) Text(station, style = flowText((26 * rk()).sp), color = c.dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
            if (np.fromPhone) barTemperature(ui.outsideTemp)?.let {
                Text(stringResource(R.string.carlink_switcher_radio_outside, it), style = flowText((19 * rk()).sp), color = c.dim, maxLines = 1,
                    modifier = Modifier.padding(top = (12.dp * rk())))
            } else Row(Modifier.padding(top = (12.dp * rk())), verticalAlignment = Alignment.CenterVertically) {
                SignalBars(np.signal, (30.dp * rk()))
                Spacer(Modifier.width((12.dp * rk())))
                val words = listOfNotNull(stringResource(when (np.signal) {
                    0 -> R.string.carlink_switcher_radio_signal_none
                    1, 2 -> R.string.carlink_switcher_radio_signal_weak
                    3 -> R.string.carlink_switcher_radio_signal_fair
                    else -> R.string.carlink_switcher_radio_signal_good
                }), np.band.ifBlank { null }, barTemperature(ui.outsideTemp)?.let { stringResource(R.string.carlink_switcher_radio_outside, it) })
                Text(words.joinToString(" · "), style = flowText((19 * rk()).sp), color = c.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Spacer(Modifier.weight(1f).heightIn(min = (10.dp * rk())))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy((18.dp * rk()))) {
                // A phone app's back and next are tracks; the radio's are a seek.
                RoundCtl(R.drawable.carlink_ic_skip_previous,
                    if (np.fromPhone) R.string.carlink_switcher_phone_previous else R.string.carlink_switcher_radio_seek_down,
                    actions::radioSeekDown, (76.dp * rk()))
                RoundCtl(if (np.playing) R.drawable.carlink_ic_pause_filled else R.drawable.carlink_ic_play_arrow_filled,
                    if (np.playing) R.string.carlink_switcher_radio_pause else R.string.carlink_switcher_radio_play,
                    actions::radioPlayPause, (88.dp * rk()), primary = true)
                RoundCtl(R.drawable.carlink_ic_skip_next,
                    if (np.fromPhone) R.string.carlink_switcher_phone_next else R.string.carlink_switcher_radio_seek_up,
                    actions::radioSeekUp, (76.dp * rk()))
            }
        }
        // The last songs heard, radio and phone (the driver asked for them on the right).
        if (ui.recentSongs.isNotEmpty()) {
            Spacer(Modifier.width((s.gap * RADIO_SCALE)))
            Box(Modifier.width(1.dp).fillMaxHeight().background(c.line))
            Spacer(Modifier.width((s.gap * RADIO_SCALE)))
            // Fork: the list takes the song's height and never sets it, so the panel no longer grows past
            // the screen and scrolls (the driver asked).
            RecentSongs(ui.recentSongs, Modifier.width(RECENT_WIDTH * rk()).then(NoIntrinsicHeight).fillMaxHeight())
        }
    }
    // The saved stations.
    if (np.presets.isNotEmpty()) {
        Spacer(Modifier.height((s.gap * RADIO_SCALE) * 1.2f))
        PresetRow(np, actions)
    }
}

/** Fork: reports no height of its own to intrinsic measuring, so a row sized by its other children decides it. */
private val NoIntrinsicHeight = object : androidx.compose.ui.layout.LayoutModifier {
    override fun androidx.compose.ui.layout.MeasureScope.measure(measurable: androidx.compose.ui.layout.Measurable,
        constraints: androidx.compose.ui.unit.Constraints): androidx.compose.ui.layout.MeasureResult {
        val p = measurable.measure(constraints)
        return layout(p.width, p.height) { p.place(0, 0) }
    }
    override fun androidx.compose.ui.layout.IntrinsicMeasureScope.minIntrinsicHeight(
        measurable: androidx.compose.ui.layout.IntrinsicMeasurable, width: Int) = 0
    override fun androidx.compose.ui.layout.IntrinsicMeasureScope.maxIntrinsicHeight(
        measurable: androidx.compose.ui.layout.IntrinsicMeasurable, width: Int) = 0
}

/** Fork: the last songs heard, newest first: a small cover, the title, and the artist with where it played and when. */
@Composable
private fun RecentSongs(songs: List<RecentSong>, modifier: Modifier) {
    val c = flowColors
    val context = androidx.compose.ui.platform.LocalContext.current
    val clock = remember { android.text.format.DateFormat.getTimeFormat(context) }
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
    // As many whole rows as the height holds (up to five): none is cut off.
    val heading = (17 * rk() * 1.5f).dp + (6.dp * rk())
    val fits = if (maxHeight == Dp.Infinity) 5 else ((maxHeight - heading) / (46.dp * rk())).toInt().coerceIn(1, 5)
    Column(Modifier.fillMaxSize()) {
        Text(stringResource(R.string.carlink_switcher_recent_songs), style = flowText((17 * rk()).sp, FontWeight.SemiBold), color = c.dim,
            maxLines = 1, modifier = Modifier.padding(bottom = (6.dp * rk())))
        for (song in songs.take(fits)) {
            Row(Modifier.fillMaxWidth().weight(1f), verticalAlignment = Alignment.CenterVertically) {
                val thumb = (38.dp * rk())
                Box(Modifier.size(thumb).clip(RoundedCornerShape(thumb * 0.2f)).background(c.hi), contentAlignment = Alignment.Center) {
                    if (song.cover != null) Image(song.cover, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                    else Icon(painterResource(R.drawable.carlink_ic_play_arrow), null, Modifier.size(thumb * 0.5f), tint = c.dim)
                }
                Spacer(Modifier.width((10.dp * rk())))
                Column(Modifier.weight(1f)) {
                    // The title with its time; under it the artist and where it played.
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(song.title, style = flowText((17 * rk()).sp, FontWeight.SemiBold), color = c.fg, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        Spacer(Modifier.width((8.dp * rk())))
                        Text(clock.format(java.util.Date(song.at)), style = flowText((14 * rk()).sp), color = c.dim, maxLines = 1, softWrap = false)
                    }
                    Text(listOf(song.artist, song.source).filter { it.isNotBlank() }.joinToString(" · "),
                        style = flowText((15 * rk()).sp), color = c.dim, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}
}

/** A top-row pill: icon and words; [primary] is accent-filled. */
@Composable
private fun Pill(icon: Int, text: String, onClick: () -> Unit, primary: Boolean = false) {
    val c = flowColors
    val s = flowSizes
    val shape = RoundedCornerShape((s.radius * RADIO_SCALE) * 1.4f)
    Row(Modifier.heightIn(min = (s.button * RADIO_SCALE) * 0.62f).clip(shape)
            .then(if (primary) Modifier.background(c.acc, shape) else Modifier.background(c.hi, shape).border(1.dp, c.line, shape))
            .flowFocus(shape).clickable(role = Role.Button, onClick = onClick).padding(horizontal = (22.dp * rk())),
        verticalAlignment = Alignment.CenterVertically) {
        val fg = if (primary) c.onAcc else c.fg
        Icon(painterResource(icon), null, Modifier.size((s.icon * RADIO_SCALE)), tint = fg)
        Spacer(Modifier.width((10.dp * rk())))
        Text(text, style = flowText((22 * rk()).sp, FontWeight.SemiBold), color = fg, maxLines = 1)
    }
}

/** A round transport button; [primary] is the accent-filled play/pause. */
@Composable
private fun RoundCtl(iconRes: Int, labelRes: Int, onClick: () -> Unit, size: Dp, primary: Boolean = false) {
    val c = flowColors
    Box(Modifier.size(size).clip(CircleShape)
            .then(if (primary) Modifier.background(c.acc, CircleShape) else Modifier.background(c.hi, CircleShape).border(1.dp, c.line, CircleShape))
            .flowFocus(CircleShape)
            .clickable(role = Role.Button, onClickLabel = stringResource(labelRes), onClick = onClick),
        contentAlignment = Alignment.Center) {
        Icon(painterResource(iconRes), stringResource(labelRes), Modifier.size(size * 0.45f), tint = if (primary) c.onAcc else c.fg)
    }
}

/** The saved stations, six to the panel's width; more swipe in sideways. Opens with the tuned one in view. */
@Composable
private fun PresetRow(np: NowPlaying, actions: SwitcherActions) {
    val gap = (12.dp * rk())
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tile = (maxWidth - gap * 5) / 6
        val scroll = rememberScrollState()
        val step = with(LocalDensity.current) { (tile + gap).roundToPx() }
        val current = np.presets.indexOfFirst { it.frequencyKhz == np.frequencyKhz }
        LaunchedEffect(current) { if (current >= 6) scroll.scrollTo(step * (current - 5)) }
        Row(Modifier.horizontalScroll(scroll).height(IntrinsicSize.Min), horizontalArrangement = Arrangement.spacedBy(gap)) {
            for (preset in np.presets) PresetTile(preset, preset.frequencyKhz == np.frequencyKhz, { actions.radioTune(preset.frequencyKhz) },
                Modifier.width(tile))
        }
    }
}

/** One saved station: its frequency large, its name under it (none when it has no name); [current] outlined in the accent. */
@Composable
private fun PresetTile(preset: RadioPreset, current: Boolean, onClick: () -> Unit, modifier: Modifier) {
    val c = flowColors
    val shape = RoundedCornerShape((18.dp * rk()))
    Column(
        modifier.fillMaxHeight().heightIn(min = (78.dp * rk())).clip(shape)
            .background(if (current) c.acc.copy(alpha = 0.16f) else c.hi, shape)
            .border(if (current) 2.dp else 1.dp, if (current) c.acc else c.line, shape)
            .flowFocus(shape)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = (6.dp * rk()), vertical = (8.dp * rk())),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(preset.frequency, style = flowText((24 * rk()).sp, FontWeight.Bold), color = if (current) c.accText else c.fg, maxLines = 1)
        if (preset.displayName.isNotBlank())
            Text(preset.displayName, style = flowText((16 * rk()).sp), color = c.dim, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(top = 2.dp))
    }
}

/** 0-5 signal bars, [tall] at the fifth, green when lit: drawn as the radio bar draws them. */
@Composable
private fun SignalBars(level: Int, tall: Dp) {
    val c = flowColors
    val on = signalGreen()
    val h = tall / 0.515f
    Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(h * 0.04f)) {
        for (i in 1..5) {
            Box(Modifier.width(h * 0.075f).height(h * (0.14f + 0.075f * i)).clip(RoundedCornerShape(h * 0.02f))
                .background(if (i <= level) on else c.fg.copy(alpha = 0.18f)))
        }
    }
}

/** A dock cell on the panel's raised grey, at least a car touch target tall. */
@Composable
private fun Tile(modifier: Modifier, onClick: (() -> Unit)? = null, content: @Composable () -> Unit) {
    val s = flowSizes
    val shape = RoundedCornerShape(s.radius)
    Box(
        modifier.fillMaxHeight().heightIn(min = s.kvRow * 1.25f)
            .then(if (onClick != null) Modifier.flowFocus(shape) else Modifier)
            .background(flowColors.hi, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClick = onClick) else Modifier),
        contentAlignment = Alignment.CenterStart,
    ) { content() }
}

@Composable
private fun sizeValue(ui: SwitcherUi): String =
    if (ui.interfaceSize == InterfaceSize.CUSTOM) stringResource(R.string.carlink_switcher_size_percent, ui.sizePercent)
    else interfaceSizeLabel(ui.interfaceSize)

// --- Main page: reconnecting and stopped -----------------------------------------------------

/** Home's live steps and its notice, with Cancel and Open CarLink. */
@Composable
private fun ColumnScope.StepsPage(ui: SwitcherUi, actions: SwitcherActions) {
    val s = flowSizes
    val link = ui.link
    val step = link.step.coerceIn(1, 4)
    PanelHeader(stringResource(if (ui.reconnecting) R.string.carlink_switcher_reconnecting else R.string.carlink_home_eyebrow_connecting),
        stringResource(R.string.carlink_switcher_step_of, step, 4))
    StepRows(link, notAnswering = link.stage == LinkStage.WAITING && link.detail == com.carlink.core.connection.DETAIL_PHONE_NOT_ANSWERING)
    noticeText(link)?.let { NoticeBox(it, noticeIcon(link), Modifier.padding(top = s.gap * 0.6f)) }
    Spacer(Modifier.height(s.gap * 0.6f))
    Buttons(stringResource(R.string.carlink_home_cancel) to actions::disconnect,
        stringResource(R.string.carlink_switcher_open_carlink) to actions::openHome, firstStyle = ButtonStyle.GHOST)
}

/** The picture stopped: Home's words for the problem, then Try again, Open CarLink and Disconnect. */
@Composable
private fun ColumnScope.ProblemPage(ui: SwitcherUi, actions: SwitcherActions) {
    val (title, body) = failureCopy(ui.link)
    Ask(stringResource(R.string.carlink_switcher_picture_stopped), title, body, error = true)
    Buttons(stringResource(R.string.carlink_home_try_again) to actions::retry,
        stringResource(R.string.carlink_switcher_open_carlink) to actions::openHome)
    Spacer(Modifier.height(10.dp))
    FlowButton(stringResource(R.string.carlink_home_disconnect), ButtonStyle.GHOST, actions::disconnect, Modifier.fillMaxWidth(), compact = true)
}

// --- Second level ------------------------------------------------------------------------------

@Composable
private fun BackHeader(title: String, onBack: () -> Unit) {
    val c = flowColors
    val s = flowSizes
    Row(Modifier.fillMaxWidth().padding(bottom = s.gap * 0.5f), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(s.button * 0.62f).flowFocus(CircleShape).clickable(role = Role.Button,
            onClickLabel = stringResource(R.string.carlink_switcher_back), onClick = onBack), contentAlignment = Alignment.Center) {
            Icon(painterResource(R.drawable.carlink_ic_arrow_back), stringResource(R.string.carlink_switcher_back), Modifier.size(s.icon),
                tint = c.dim)
        }
        Spacer(Modifier.width(8.dp))
        Text(title, style = flowText(s.heading), color = c.fg, modifier = Modifier.weight(1f).semantics { heading() })
    }
}

/** Several other phones: one row each, Switch on the right. */
@Composable
private fun ColumnScope.PhonesPage(ui: SwitcherUi, actions: SwitcherActions) {
    BackHeader(stringResource(R.string.carlink_home_switch_phone_heading)) { actions.showPage(SwitcherPage.MAIN) }
    ui.otherPhones.forEachIndexed { i, phone ->
        PanelRow(phoneIcon(phone.kind), isolate(phone.name), phoneSub(phone, ui), { actions.askSwitch(phone) }, first = i == 0) {
            SwitchMini()
        }
    }
}

/** Picture size (#83): the presets, and Smaller / Larger in 5 % steps, applied to the live picture where the session can. */
@Composable
private fun ColumnScope.SizePage(ui: SwitcherUi, actions: SwitcherActions) {
    val c = flowColors
    val s = flowSizes
    BackHeader(stringResource(R.string.carlink_switcher_picture_size)) { actions.showPage(SwitcherPage.MAIN) }
    val presets = listOf(InterfaceSize.SMALL, InterfaceSize.MEDIUM, InterfaceSize.LARGE, InterfaceSize.EXTRA_LARGE)
    FlowSegmented(presets.map { it to interfaceSizeLabel(it) }, ui.interfaceSize.takeIf { it in presets },
        { size -> if (size != ui.interfaceSize) actions.setInterfaceSize(size) }, wrapBelow = 0.dp)
    // Held upright, Android Auto stops growing at about Medium (sizesThatGrow).
    val largest = ui.sizesThatGrow?.lastOrNull()?.takeIf { ui.sizesThatGrow.size < presets.size }
    Spacer(Modifier.height(s.gap))
    Row(verticalAlignment = Alignment.CenterVertically) {
        FlowButton(stringResource(R.string.carlink_switcher_smaller), ButtonStyle.GHOST,
            { actions.setSizePercent((ui.sizePercent - SIZE_STEP).coerceIn(ui.sizeRange)) }, Modifier.weight(1f), compact = true, sidePadding = 12.dp)
        Text(stringResource(R.string.carlink_switcher_size_percent, ui.sizePercent), style = flowTitle(s.heading * 1.33f),
            color = c.fg, textAlign = TextAlign.Center, maxLines = 1,
            modifier = Modifier.widthIn(min = s.button * 1.25f).padding(horizontal = 8.dp).semantics { liveRegion = LiveRegionMode.Polite })
        FlowButton(stringResource(R.string.carlink_switcher_larger), ButtonStyle.GHOST,
            { actions.setSizePercent((ui.sizePercent + SIZE_STEP).coerceIn(ui.sizeRange)) }, Modifier.weight(1f), compact = true, sidePadding = 12.dp)
    }
    Spacer(Modifier.height(s.gap * 0.8f))
    if (ui.sizePending) {
        Text(stringResource(R.string.carlink_switcher_size_pending), style = flowText(s.label, line = 1.4f), color = c.warn,
            modifier = Modifier.padding(horizontal = 6.dp).semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.height(s.gap * 0.6f))
        FlowButton(stringResource(R.string.carlink_switcher_size_reconnect), ButtonStyle.SOLID, actions::reconnectForSize,
            Modifier.fillMaxWidth(), compact = true)
    } else {
        Text(if (largest != null) stringResource(R.string.carlink_switcher_size_upright, interfaceSizeLabel(largest))
            else stringResource(R.string.carlink_switcher_size_hint, ui.link.engine?.let { engineName(it) }.orEmpty()),
            style = flowText(s.label, line = 1.4f), color = c.dim, modifier = Modifier.padding(horizontal = 6.dp))
    }
}

/** Smaller / Larger move the picture by this many percent. */
private const val SIZE_STEP = 5

// --- Shared pieces -----------------------------------------------------------------------------

/** A question or a short statement at the top of the card: an optional coloured kicker, the light title, the dim line. */
@Composable
private fun Ask(kick: String?, title: String, body: String, error: Boolean = false) {
    val c = flowColors
    val s = flowSizes
    Column(Modifier.padding(start = 8.dp, end = 8.dp, top = 6.dp, bottom = s.gap * 0.8f)
        .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        if (kick != null) Text(kick, style = flowText(s.label, FontWeight.Medium), color = if (error) c.err else c.accText)
        Text(title, style = flowTitle(s.heading * 1.45f), color = c.fg, modifier = Modifier.padding(top = 6.dp).semantics { heading() })
        Text(body, style = flowText(s.value, line = 1.4f), color = c.dim, modifier = Modifier.padding(top = 10.dp))
    }
}

/** Two buttons side by side: the first solid unless both are quiet; the wheel's focus on the first (or the second). */
@Composable
private fun Buttons(first: Pair<String, () -> Unit>, second: Pair<String, () -> Unit>, focusSecond: Boolean = false,
                    firstStyle: ButtonStyle = ButtonStyle.SOLID) {
    val focus = remember { FocusRequester() }
    Row(Modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
        FlowButton(first.first, firstStyle, first.second, Modifier.weight(1f).then(if (!focusSecond) Modifier.focusRequester(focus) else Modifier),
            compact = true, sidePadding = 12.dp)
        FlowButton(second.first, ButtonStyle.GHOST, second.second,
            Modifier.weight(1f).then(if (focusSecond) Modifier.focusRequester(focus) else Modifier), compact = true, sidePadding = 12.dp)
    }
}

// --- The switch prompt -------------------------------------------------------------------------

/**
 * A second phone was plugged in: "Switch to <phone>?" with Switch (focused) and Not now, and a
 * line that drains until [deadline] (uptime), when the controller answers Not now. Outside taps
 * do not answer it.
 */
@Composable
fun SwitchPromptCard(phoneName: String, newEngine: Engine, currentEngine: Engine, newTransport: Transport, deadline: Long,
                     totalMillis: Long, onSwitch: () -> Unit, onDecline: () -> Unit, modifier: Modifier = Modifier) {
    FlowMaterial {
        val c = flowColors
        val s = flowSizes
        SwitcherCard(modifier.width(switcherPanelWidth(SwitcherPage.MAIN))) {
            Ask(stringResource(R.string.carlink_switcher_plugged_in), stringResource(R.string.carlink_home_switch_title, isolate(phoneName)),
                stringResource(R.string.carlink_switcher_prompt_body, engineName(newEngine),
                    stringResource(if (newTransport == Transport.USB) R.string.carlink_transport_usb_cable else R.string.carlink_transport_wireless),
                    engineName(currentEngine)))
            val focus = remember { FocusRequester() }
            Row(Modifier.fillMaxWidth().focusGroup(), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                FlowButton(stringResource(R.string.carlink_home_switch_action), ButtonStyle.SOLID, onSwitch,
                    Modifier.weight(1f).focusRequester(focus), compact = true, sidePadding = 12.dp)
                FlowButton(stringResource(R.string.carlink_switcher_not_now), ButtonStyle.GHOST, onDecline, Modifier.weight(1f), compact = true,
                    sidePadding = 12.dp)
            }
            LaunchedEffect(Unit) { delay(16); runCatching { focus.requestFocus() } }
            // A clock, not an animation: it also runs with "Remove animations", and redraws twice a second at most.
            var now by remember { mutableLongStateOf(android.os.SystemClock.uptimeMillis()) }
            LaunchedEffect(deadline) {
                while (now < deadline) { delay(500); now = android.os.SystemClock.uptimeMillis() }
            }
            val left = ((deadline - now).toFloat() / totalMillis).coerceIn(0f, 1f)
            BoxWithConstraints(Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp, top = s.gap * 0.8f).height(2.dp)
                .background(c.line, RoundedCornerShape(1.dp))) {
                Box(Modifier.fillMaxHeight().width(maxWidth * left).background(c.accText, RoundedCornerShape(1.dp)))
            }
        }
    }
}

// --- The button --------------------------------------------------------------------------------

/** The button's glyph and its size in the disc (a share of the diameter, by eye: each glyph fills its box differently). */
data class SwitcherIcon(@DrawableRes val res: Int?, val fraction: Float)

/**
 * The one place that picks the button's glyph: the running phone's, or CarLink's mark (res null:
 * it is two layers) before the session knows its engine. Apple's and Google's logos are not
 * allowed in other apps: CarPlay gets an iPhone outline drawn for CarLink, Android Auto the
 * Android robot (Material Symbols, free to use). Fork: Android Auto shows a radio instead of the robot
 * (the driver asked for it on the MT8163 stereo).
 */
fun switcherIcon(engine: Engine?): SwitcherIcon = when (engine) {
    Engine.CARPLAY -> SwitcherIcon(R.drawable.carlink_ic_iphone, 0.56f)
    Engine.ANDROID_AUTO -> SwitcherIcon(R.drawable.carlink_ic_radio, 0.5f)
    null -> SwitcherIcon(null, 0.52f)
}

/**
 * Fork: the outside temperature as the radio bar shows it, with its unit ("41℉" → "41°F", "-5 °C" →
 * "-5°C"; "41" → "41°"); null when [text] has no number.
 */
fun barTemperature(text: String?): String? {
    val number = buttonTemperature(text) ?: return null
    val unit = when {
        text!!.contains('℉') || text.contains('F', ignoreCase = true) -> "F"
        text.contains('℃') || text.contains('C', ignoreCase = true) -> "C"
        else -> ""
    }
    return number + unit
}

/**
 * Fork: the outside temperature as the button shows it, the number and a degree sign ("41℉" → "41°",
 * "-5℃" → "-5°"); null when [text] has no number.
 */
fun buttonTemperature(text: String?): String? =
    text?.let { Regex("""-?\d+""").find(it)?.value }?.let { "$it°" }

/**
 * The floating button: a 72 dp disc (in its 76 dp touch window) with the running phone's glyph
 * and one status dot. [active] while its panel is open (an accent ring). Fading is done by its window.
 * Fork: while Android Auto runs and the stereo has reported [outsideTemp], the glyph is an open square
 * with the temperature in it (the driver asked for it on the MT8163 stereo).
 */
@Composable
fun SwitcherButton(engine: Engine?, status: SwitcherStatus, active: Boolean, modifier: Modifier = Modifier, outsideTemp: String? = null, cover: ImageBitmap? = null) {
    FlowMaterial {
        val c = flowColors
        // Fork: solid, not see-through (the driver asked for it on the MT8163 stereo).
        val disc = if (c.dark) Color(0xFF0D0D0E) else Color(0xFFFFFFFF)
        val lite = LocalLiteRendering.current
        // Sized by its window (76 dp in CarLink's own scale), the disc a share of it, so the two always agree.
        BoxWithConstraints(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            val size = maxWidth * (com.carlink.app.switcher.ButtonGeometry.DISC_DP.toFloat() / com.carlink.app.switcher.ButtonGeometry.TOUCH_DP)
            Box(
                Modifier.size(size)
                    .then(if (lite) Modifier else Modifier.shadow(3.dp, CircleShape, ambientColor = Color.Black, spotColor = Color.Black))
                    .background(disc, CircleShape)
                    .border(if (active) 2.dp else 1.dp, if (active) c.accText else c.fg.copy(alpha = 0.18f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                val icon = switcherIcon(engine)
                val temp = if (engine == Engine.ANDROID_AUTO) buttonTemperature(outsideTemp) else null
                if (cover != null) {
                    // Fork: the song's cover art, so the driver sees the radio at a glance.
                    val box = size * 0.72f
                    Image(cover, null, Modifier.size(box).clip(RoundedCornerShape(size * 0.14f)), contentScale = ContentScale.Crop)
                }
                else if (temp != null) {
                    // An open square, as large as fits in the disc, with the temperature centred in it.
                    val box = size * 0.66f
                    Box(Modifier.size(box).border(size * 0.035f, c.fg, RoundedCornerShape(size * 0.08f)), contentAlignment = Alignment.Center) {
                        val sp = with(LocalDensity.current) { (box * if (temp.length <= 3) 0.47f else 0.36f).toSp() }
                        Text(temp, color = c.fg, fontSize = sp, fontWeight = FontWeight.SemiBold, maxLines = 1, softWrap = false,
                            style = LocalTextStyle.current.copy(platformStyle = PlatformTextStyle(includeFontPadding = false)))
                    }
                }
                else if (icon.res != null) Icon(painterResource(icon.res), null, Modifier.size(size * icon.fraction), tint = c.fg)
                else com.carlink.app.ui.components.CarLinkMark(Modifier.size(size * icon.fraction), primaryTint = c.fg, accentTint = c.acc)
            }
            // The dot sits on the disc's upper right with a ring of the disc's colour, so it reads on any picture.
            val unit = size / com.carlink.app.switcher.ButtonGeometry.DISC_DP
            Box(Modifier.align(Alignment.TopEnd).padding(top = unit * 6, end = unit * 6).size(unit * 20).background(disc, CircleShape),
                contentAlignment = Alignment.Center) {
                Box(Modifier.size(unit * 14).background(statusColor(status), CircleShape))
            }
        }
    }
}

/**
 * Fork: the button as the radio bar while OpenRadioFM plays (the driver's prototype): signal,
 * "Artist — Song" over the frequency and station, and the outside [temp]. Solid, day or night like the
 * disc; sized by its window, every part a share of its height so it reads the same on any screen.
 * A tap opens the panel and a long press drags it, as with the disc (its window handles both).
 */
@Composable
fun SwitcherBar(np: NowPlaying, temp: String?, status: SwitcherStatus, active: Boolean,
                modifier: Modifier = Modifier) {
    FlowMaterial {
        val c = flowColors
        val surface = if (c.dark) Color(0xFF15181D) else Color(0xFFF6F8FA)
        val lite = LocalLiteRendering.current
        BoxWithConstraints(modifier.fillMaxSize()) {
            // A thin inset inside the window for the shadow and the status dot.
            val inset = maxHeight * 0.03f
            val h = maxHeight - inset * 2
            // The text, signal and temperature keep the sizes they had on the taller bar (the driver
            // asked for a 20 % lower bar with no gaps): u is that bar's height.
            val u = h * 1.19f
            val shape = RoundedCornerShape(h * 0.18f)
            val density = LocalDensity.current
            fun sp(dp: androidx.compose.ui.unit.Dp) = with(density) { dp.toSp() }
            // No cover on the bar, and the text right up to its ends (the driver asked): just clear of the outline
            // and its less-rounded corners.
            val edge = h * 0.08f
            Row(
                Modifier.fillMaxSize().padding(inset)
                    .then(if (lite) Modifier else Modifier.shadow(3.dp, shape, ambientColor = Color.Black, spotColor = Color.Black))
                    .background(surface, shape)
                    // A thin outline that stands out from the map: black by day, white by night (the driver asked).
                    .border(if (active) 2.dp else 1.5.dp, if (active) c.accText else (if (c.dark) Color.White else Color.Black), shape)
                    .padding(horizontal = edge),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                    val tight = LocalTextStyle.current.copy(platformStyle = PlatformTextStyle(includeFontPadding = false))
                    // The theme's line height is for its own sizes: set ours, or the second line is cut off.
                    ScrollingText(np.headline, tight.copy(fontSize = sp(u * 0.25f), lineHeight = sp(u * 0.3f), fontWeight = FontWeight.Bold), c.fg)
                    // The frequency and station, with the signal small at the end of that line (the driver
                    // asked for it there, so the bar could be shorter).
                    Spacer(Modifier.height(u * 0.02f))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(np.subline, color = c.dim, fontSize = sp(u * 0.19f), lineHeight = sp(u * 0.23f), maxLines = 1,
                            overflow = TextOverflow.Ellipsis, style = tight, modifier = Modifier.weight(1f))
                        // No signal for a phone app: it has none.
                        if (!np.fromPhone) {
                            Spacer(Modifier.width(u * 0.06f))
                            val g = u * 0.36f
                            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(g * 0.045f)) {
                                for (i in 1..5) {
                                    Box(Modifier.width(g * 0.08f).height(g * (0.14f + 0.075f * i)).clip(RoundedCornerShape(g * 0.02f))
                                        .background(if (i <= np.signal) signalGreen() else c.fg.copy(alpha = 0.18f)))
                                }
                            }
                        }
                    }
                }
                // The temperature over a big clock (the driver asked for the time there, easy to read).
                Spacer(Modifier.width(u * 0.1f))
                Box(Modifier.width(1.dp).height(h * 0.7f).background(c.fg.copy(alpha = 0.14f)))
                Spacer(Modifier.width(u * 0.1f))
                Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    val tight = LocalTextStyle.current.copy(platformStyle = PlatformTextStyle(includeFontPadding = false))
                    if (temp != null)
                        Text(temp, color = c.fg, fontSize = sp(u * 0.3f), lineHeight = sp(u * 0.31f), fontWeight = FontWeight.Bold, maxLines = 1,
                            softWrap = false, style = tight)
                    Text(rememberClock(), color = c.fg, fontSize = sp(u * 0.36f), lineHeight = sp(u * 0.39f), fontWeight = FontWeight.Bold,
                        maxLines = 1, softWrap = false, style = tight.copy(fontFeatureSettings = "tnum"))
                }
            }
            // The status dot on the bar's upper right, ringed in its colour, as on the disc.
            Box(Modifier.align(Alignment.TopEnd).size(u * 0.2f).background(surface, CircleShape), contentAlignment = Alignment.Center) {
                Box(Modifier.size(u * 0.13f).background(statusColor(status), CircleShape))
            }
        }
    }
}

/** Fork: the time as the stereo shows it ("2:45", or "14:45" in 24-hour mode), kept current to the minute. */
@Composable
private fun rememberClock(): String {
    val context = androidx.compose.ui.platform.LocalContext.current
    var now by androidx.compose.runtime.remember { androidx.compose.runtime.mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(Unit) {
        while (true) {
            now = System.currentTimeMillis()
            delay(60_000L - now % 60_000L + 50L)
        }
    }
    val pattern = if (android.text.format.DateFormat.is24HourFormat(context)) "H:mm" else "h:mm"
    return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(now))
}

@Composable
private fun statusColor(status: SwitcherStatus): Color = with(flowColors) {
    when (status) {
        SwitcherStatus.OK -> ok
        SwitcherStatus.LIVE -> accText
        SwitcherStatus.WARN -> warn
        SwitcherStatus.ERR -> err
    }
}

/** The phones the panel offers: paired, of a known kind, and not the one projecting. */
fun switchCandidates(phones: List<PairedPhone>, currentAddress: String?, currentName: String?, currentEngine: Engine? = null): List<PairedPhone> =
    phones.filter { phone ->
        // USB sessions have no address; their name (before the list's address ending) is all CarLink knows.
        phone.kind != PhoneKind.UNKNOWN &&
            !com.carlink.core.detect.PhonesRepository.isSessionPhone(phone, currentAddress, currentName, currentEngine)
    }
