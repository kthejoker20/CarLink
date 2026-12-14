package com.carlink.app.ui.switcher

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.carlink.app.R
import com.carlink.app.switcher.DayCast
import com.carlink.app.switcher.HourCast
import com.carlink.app.switcher.WeatherUi
import com.carlink.app.ui.flow.flowColors
import com.carlink.app.ui.flow.flowSizes
import com.carlink.app.ui.flow.flowText

/**
 * Fork: the weather screen behind the bar's clock (the driver asked): almost the whole screen, the
 * radar on the left, the next 24 hours and five days on the right. [radar] draws the radar picture
 * (an animated image on the stereo; a still in the gallery). A tap outside the card closes it.
 */
/** Fork: the driver could not read the first size in the car: everything on the weather screen is 1.5× that. */
private const val WEATHER_SCALE = 1.5f
/** Fork: the forecast's words and numbers, a quarter bigger again (the driver asked); pictures and buttons keep [WEATHER_SCALE]. */
private const val WEATHER_TEXT = 1.25f

@Composable
private fun weatherScale(): Float = flowSizes.button / 96.dp * WEATHER_SCALE

/** Fork: the zoom row under the radar: how far it spans ("235 miles across") and − / + (null at the last step). */
data class RadarZoom(val label: String, val onIn: (() -> Unit)?, val onOut: (() -> Unit)?)

@Composable
fun WeatherOverlay(ui: WeatherUi, updated: String?, onClose: () -> Unit, radarZoom: RadarZoom? = null,
                   onHome: (() -> Unit)? = null,
                   radar: @Composable (Modifier) -> Unit) {
    val c = flowColors
    val k = weatherScale()
    val noRipple = remember { MutableInteractionSource() }
    Box(Modifier.fillMaxSize().clickable(noRipple, indication = null, onClick = onClose).padding(horizontal = 12.dp * k, vertical = 8.dp * k),
        contentAlignment = Alignment.Center) {
        val shape = RoundedCornerShape(28.dp * k)
        Column(Modifier.fillMaxSize().pointerInput(Unit) { detectTapGestures {} }.clip(shape).background(c.panel, shape)
                .border(1.dp, c.line, shape).padding(horizontal = 14.dp * k, vertical = 10.dp * k)) {
            // Title row.
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val place = (ui as? WeatherUi.Ready)?.report?.place.orEmpty()
                Text(stringResource(R.string.carlink_weather_title) + if (place.isNotBlank()) " · $place" else "",
                    style = flowText((30 * k).sp, FontWeight.Bold), color = c.fg, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f))
                if (updated != null) Text(stringResource(R.string.carlink_weather_updated, updated), style = flowText((18 * k * WEATHER_TEXT).sp), color = c.dim,
                    modifier = Modifier.padding(horizontal = 16.dp * k))
                val x = RoundedCornerShape(16.dp * k)
                // Fork: the way back to CarLink Home, now that the bar's song opens the radio app (the driver asked).
                if (onHome != null) {
                    val home = stringResource(R.string.carlink_switcher_open_carlink)
                    Row(Modifier.height(48.dp * k).clip(x).background(c.hi, x).border(1.dp, c.line, x)
                            .clickable(role = Role.Button, onClickLabel = home, onClick = onHome).padding(horizontal = 14.dp * k),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(painterResource(R.drawable.carlink_ic_home), null, Modifier.size(26.dp * k), tint = c.fg)
                        Spacer(Modifier.width(8.dp * k))
                        Text(home, style = flowText((20 * k).sp, FontWeight.Bold), color = c.fg, maxLines = 1)
                    }
                    Spacer(Modifier.width(10.dp * k))
                }
                Box(Modifier.size(48.dp * k).clip(x).background(c.hi, x).border(1.dp, c.line, x)
                        .clickable(role = Role.Button, onClickLabel = stringResource(R.string.carlink_switcher_radio_close), onClick = onClose),
                    contentAlignment = Alignment.Center) {
                    Icon(painterResource(R.drawable.carlink_ic_close), stringResource(R.string.carlink_switcher_radio_close),
                        Modifier.size(26.dp * k), tint = c.dim)
                }
            }
            Spacer(Modifier.height(6.dp * k))
            when (ui) {
                is WeatherUi.Ready -> Row(Modifier.fillMaxSize()) {
                    // Radar, and its zoom under it.
                    Column(Modifier.weight(0.36f).fillMaxHeight()) {
                        val r = RoundedCornerShape(20.dp * k)
                        Box(Modifier.weight(1f).fillMaxWidth().clip(r).background(c.hi, r).border(1.dp, c.line, r),
                            contentAlignment = Alignment.Center) { radar(Modifier.fillMaxSize()) }
                        if (radarZoom != null) {
                            Spacer(Modifier.height(6.dp * k))
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                ZoomButton("−", stringResource(R.string.carlink_weather_zoom_out), radarZoom.onOut, k)
                                FitText(radarZoom.label, (19 * k * WEATHER_TEXT), c.dim, Modifier.weight(1f),
                                    androidx.compose.ui.text.style.TextAlign.Center)
                                ZoomButton("+", stringResource(R.string.carlink_weather_zoom_in), radarZoom.onIn, k)
                            }
                        }
                    }
                    Spacer(Modifier.width(14.dp * k))
                    Column(Modifier.weight(0.64f).fillMaxHeight()) {
                        Label(stringResource(R.string.carlink_weather_hourly), k)
                        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(10.dp * k)) {
                            ui.report.hours.forEach { HourTile(it, k) }
                        }
                        Spacer(Modifier.height(8.dp * k))
                        Label(stringResource(R.string.carlink_weather_daily), k)
                        Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(5.dp * k)) {
                            ui.report.days.forEach { DayRow(it, k) }
                        }
                    }
                }
                else -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(stringResource(when (ui) {
                        WeatherUi.Locating -> R.string.carlink_weather_locating
                        WeatherUi.NoLocation -> R.string.carlink_weather_no_location
                        WeatherUi.Failed -> R.string.carlink_weather_failed
                        else -> R.string.carlink_weather_loading
                    }), style = flowText((26 * k).sp), color = c.dim)
                }
            }
        }
    }
}

@Composable
private fun ZoomButton(symbol: String, label: String, onClick: (() -> Unit)?, k: Float) {
    val c = flowColors
    val shape = RoundedCornerShape(16.dp * k)
    Box(Modifier.size(width = 80.dp * k, height = 46.dp * k).clip(shape).background(c.hi, shape).border(1.dp, c.line, shape)
            .then(if (onClick != null) Modifier.clickable(role = Role.Button, onClickLabel = label, onClick = onClick) else Modifier),
        contentAlignment = Alignment.Center) {
        Text(symbol, style = flowText((34 * k).sp, FontWeight.Bold), color = if (onClick != null) c.fg else c.dim.copy(alpha = 0.4f))
    }
}

/**
 * Fork: one line at [size] sp, made smaller (down to two thirds) only when it would not fit, so a long
 * forecast ("Rain And Snow Likely") or "235 miles across" is read whole instead of cut off.
 */
@Composable
private fun FitText(text: String, size: Float, color: androidx.compose.ui.graphics.Color, modifier: Modifier,
                    align: androidx.compose.ui.text.style.TextAlign? = null) {
    androidx.compose.foundation.layout.BoxWithConstraints(modifier) {
        val measurer = androidx.compose.ui.text.rememberTextMeasurer()
        val room = constraints.maxWidth
        var fit = size
        while (fit > size * 0.66f &&
            measurer.measure(text, flowText(fit.sp), maxLines = 1, softWrap = false).size.width > room) fit -= 0.5f
        Text(text, style = flowText(fit.sp), color = color, maxLines = 1, softWrap = false,
            overflow = TextOverflow.Ellipsis, textAlign = align, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
private fun Label(text: String, k: Float) =
    Text(text.uppercase(), style = flowText((16 * k * WEATHER_TEXT).sp, FontWeight.SemiBold, tracking = 1.sp), color = flowColors.dim,
        modifier = Modifier.padding(bottom = 2.dp * k))

@Composable
private fun HourTile(h: HourCast, k: Float) {
    val c = flowColors
    val shape = RoundedCornerShape(16.dp * k)
    Column(Modifier.width(104.dp * k).clip(shape).background(c.hi, shape).border(1.dp, c.line, shape).padding(vertical = 3.dp * k),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Text(h.time, style = flowText((17 * k * WEATHER_TEXT).sp), color = c.dim, maxLines = 1)
        Text(weatherEmoji(h.short, h.isDay), style = flowText((32 * k).sp, line = 1.1f), maxLines = 1)
        Text("${h.temp}°", style = flowText((26 * k * WEATHER_TEXT).sp, FontWeight.Bold), color = c.fg, maxLines = 1)
        Text(h.precip?.takeIf { it > 0 }?.let { "💧$it%" } ?: " ", style = flowText((15 * k * WEATHER_TEXT).sp), color = c.dim, maxLines = 1)
    }
}

@Composable
private fun DayRow(d: DayCast, k: Float) {
    val c = flowColors
    val shape = RoundedCornerShape(16.dp * k)
    Row(Modifier.fillMaxWidth().clip(shape).background(c.hi, shape).border(1.dp, c.line, shape).padding(horizontal = 14.dp * k, vertical = 2.dp * k),
        verticalAlignment = Alignment.CenterVertically) {
        Text(d.name, style = flowText((22 * k * WEATHER_TEXT).sp, FontWeight.SemiBold), color = c.fg, maxLines = 1, modifier = Modifier.width(108.dp * k))
        Text(weatherEmoji(d.short, d.high != null), style = flowText((30 * k).sp), maxLines = 1, modifier = Modifier.width(52.dp * k))
        FitText(d.short, 18 * k * WEATHER_TEXT, c.dim, Modifier.weight(1f))
        Text(d.precip?.takeIf { it > 0 }?.let { "💧$it%" } ?: "", style = flowText((17 * k * WEATHER_TEXT).sp), color = c.dim, maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp * k))
        Text(d.high?.let { "$it°" } ?: "", style = flowText((24 * k * WEATHER_TEXT).sp, FontWeight.Bold), color = c.fg, maxLines = 1)
        Text(d.low?.let { " / $it°" } ?: "", style = flowText((22 * k * WEATHER_TEXT).sp), color = c.dim, maxLines = 1)
    }
}

/**
 * Fork: the radar loop: each frame in turn every half second, the newest held 2 seconds, with its time
 * in the corner; "Loading radar…" until the first one is in.
 */
@Composable
fun RadarLoop(frames: List<com.carlink.app.switcher.RadarFrame>, failed: Boolean, modifier: Modifier) {
    val c = flowColors
    val k = weatherScale()
    if (frames.isEmpty()) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(if (failed) R.string.carlink_weather_radar_failed else R.string.carlink_weather_radar_loading),
                style = flowText((20 * k).sp), color = c.dim)
        }
        return
    }
    var index by androidx.compose.runtime.remember(frames) { androidx.compose.runtime.mutableIntStateOf(0) }
    androidx.compose.runtime.LaunchedEffect(frames) {
        while (true) {
            kotlinx.coroutines.delay(if (index == frames.lastIndex) 2_000L else 500L)
            index = (index + 1) % frames.size
        }
    }
    val frame = frames[index.coerceIn(0, frames.lastIndex)]
    val bitmap = androidx.compose.runtime.remember(frame) { frame.image.asImageBitmap() }
    Box(modifier) {
        androidx.compose.foundation.Image(bitmap, null, Modifier.fillMaxSize(), contentScale = androidx.compose.ui.layout.ContentScale.Crop)
        val tag = RoundedCornerShape(10.dp * k)
        Text(frame.label, style = flowText((18 * k).sp, FontWeight.SemiBold), color = c.fg,
            modifier = Modifier.align(Alignment.BottomStart).padding(10.dp * k).background(c.panel.copy(alpha = 0.85f), tag)
                .padding(horizontal = 10.dp * k, vertical = 4.dp * k))
        // Where in the loop: a thin bar along the bottom.
        Box(Modifier.align(Alignment.BottomStart).fillMaxWidth((index + 1f) / frames.size).height(4.dp * k).background(c.acc))
    }
}

/** A picture for an NWS short forecast ("Chance Rain Showers", "Mostly Sunny"); the moon for clear nights. */
fun weatherEmoji(short: String, day: Boolean): String {
    val s = short.lowercase()
    return when {
        "thunder" in s || "t-storm" in s -> "⛈️"
        "snow" in s || "flurr" in s || "sleet" in s || "blizzard" in s || "wintry" in s || "freezing" in s -> "🌨️"
        "rain" in s || "shower" in s || "drizzle" in s -> "🌧️"
        "fog" in s || "haze" in s || "smoke" in s || "mist" in s -> "🌫️"
        "partly" in s || "mostly sunny" in s || "mostly clear" in s -> if (day) "⛅" else "☁️"
        "cloud" in s || "overcast" in s -> "☁️"
        "wind" in s || "breezy" in s || "blustery" in s -> "💨"
        "sunny" in s || "clear" in s || "fair" in s -> if (day) "☀️" else "🌙"
        else -> if (day) "🌤️" else "🌙"
    }
}

