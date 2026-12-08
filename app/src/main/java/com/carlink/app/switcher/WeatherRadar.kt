package com.carlink.app.switcher

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale
import java.util.TimeZone
import kotlin.math.PI
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** Fork: one radar picture of the loop, and the time it shows ("3:42 PM"). */
class RadarFrame(val image: Bitmap, val label: String)

/**
 * Fork: a radar loop centred on the car (the driver asked): the NWS radar mosaic (opengeo.ncep.noaa.gov
 * WMS, no key) for the last ~54 minutes over an OpenStreetMap map, the car a blue dot in the middle.
 * Map tiles are kept on the stereo for 30 days (OpenStreetMap asks for that); radar frames are small.
 */
object NwsRadar {
    const val WIDTH = 430
    const val HEIGHT = 490
    /** About 235 miles across and 270 tall at Wisconsin's latitude (the driver asked for 150 more than 80). */
    private const val ZOOM = 7
    const val FRAMES = 10
    const val STEP_MIN = 6
    private const val UA = "CarLink-weather (personal car stereo)"
    private const val EARTH = 6378137.0
    private const val TILE = 256
    private const val TILE_DAYS = 30

    /** Web-Mercator metres per pixel at [ZOOM]. */
    private val res = 2 * PI * EARTH / TILE / (1 shl ZOOM)

    private fun mercX(lon: Double) = Math.toRadians(lon) * EARTH
    private fun mercY(lat: Double) = ln(tan(PI / 4 + Math.toRadians(lat) / 2)) * EARTH

    suspend fun loop(context: Context, lat: Double, lon: Double, night: Boolean, is24h: Boolean): List<RadarFrame> = withContext(Dispatchers.IO) {
        val cx = mercX(lon)
        val cy = mercY(lat)
        val minX = cx - WIDTH / 2.0 * res
        val maxY = cy + HEIGHT / 2.0 * res
        val base = baseMap(context, minX, maxY, night)
        val now = System.currentTimeMillis()
        val times = (FRAMES - 1 downTo 0).map { now - it * STEP_MIN * 60_000L }
        val bbox = String.format(Locale.US, "%.0f,%.0f,%.0f,%.0f", minX, maxY - HEIGHT * res, minX + WIDTH * res, maxY)
        val frames = coroutineScope {
            times.mapIndexed { i, t ->
                async {
                    val time = if (i == times.lastIndex) "" else "&TIME=" + iso(t)
                    val url = "https://opengeo.ncep.noaa.gov/geoserver/conus/conus_bref_qcd/ows?service=WMS&version=1.3.0&request=GetMap" +
                        "&layers=conus_bref_qcd&styles=&crs=EPSG:3857&bbox=$bbox&width=$WIDTH&height=$HEIGHT&format=image/png&transparent=true$time"
                    runCatching { NwsWeather.bytes(url).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
                }
            }.awaitAll()
        }
        val clock = java.text.SimpleDateFormat(if (is24h) "H:mm" else "h:mm a", Locale.getDefault())
        frames.mapIndexedNotNull { i, radar -> radar?.let { RadarFrame(compose(base, it, night), clock.format(java.util.Date(times[i]))) } }
            .also { if (it.isEmpty()) throw java.io.IOException("no radar frames") }
    }

    private fun iso(t: Long): String = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:00'Z'", Locale.US)
        .apply { timeZone = TimeZone.getTimeZone("UTC") }.format(java.util.Date(t))

    /** The map under the radar: OpenStreetMap tiles at [ZOOM], cut to the picture; dimmed at night. */
    private suspend fun baseMap(context: Context, minX: Double, maxY: Double, night: Boolean): Bitmap = coroutineScope {
        val out = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(if (night) Color.rgb(30, 33, 38) else Color.rgb(236, 236, 236))
        // Pixel of the picture's top-left corner in the world at ZOOM.
        val worldPx = TILE * (1 shl ZOOM).toDouble()
        val px0 = (minX + PI * EARTH) / res
        val py0 = (PI * EARTH - maxY) / res
        val tx0 = floor(px0 / TILE).toInt()
        val ty0 = floor(py0 / TILE).toInt()
        val tx1 = floor((px0 + WIDTH) / TILE).toInt()
        val ty1 = floor((py0 + HEIGHT) / TILE).toInt()
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            if (night) colorFilter = ColorMatrixColorFilter(ColorMatrix(floatArrayOf(
                // Inverted and darkened, so the map is a dark map at night.
                -0.55f, 0f, 0f, 0f, 175f,
                0f, -0.55f, 0f, 0f, 178f,
                0f, 0f, -0.55f, 0f, 184f,
                0f, 0f, 0f, 1f, 0f)))
        }
        val tiles = (ty0..ty1).flatMap { ty -> (tx0..tx1).map { tx -> tx to ty } }.map { (tx, ty) ->
            async { Triple(tx, ty, tile(context, Math.floorMod(tx, (worldPx / TILE).toInt()), ty)) }
        }.awaitAll()
        for ((tx, ty, bmp) in tiles) {
            bmp ?: continue
            val left = (tx * TILE - px0).toInt()
            val top = (ty * TILE - py0).toInt()
            canvas.drawBitmap(bmp, null, Rect(left, top, left + TILE, top + TILE), paint)
        }
        out
    }

    private fun tile(context: Context, x: Int, y: Int): Bitmap? {
        val dir = File(context.cacheDir, "osm_tiles").apply { mkdirs() }
        val file = File(dir, "${ZOOM}_${x}_$y.png")
        if (file.isFile && System.currentTimeMillis() - file.lastModified() < TILE_DAYS * 86_400_000L) {
            BitmapFactory.decodeFile(file.path)?.let { return it }
        }
        return runCatching {
            val bytes = NwsWeather.bytes("https://tile.openstreetmap.org/$ZOOM/$x/$y.png", UA)
            file.writeBytes(bytes)
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
        }.getOrElse { if (file.isFile) BitmapFactory.decodeFile(file.path) else null }
    }

    /** The map, the radar over it, and the car in the middle. */
    private fun compose(base: Bitmap, radar: Bitmap, night: Boolean): Bitmap {
        val out = base.copy(Bitmap.Config.ARGB_8888, true)
        val canvas = Canvas(out)
        canvas.drawBitmap(radar, 0f, 0f, Paint(Paint.FILTER_BITMAP_FLAG).apply { alpha = 170 })
        val cx = WIDTH / 2f
        val cy = HEIGHT / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.argb(70, 0, 0, 0); canvas.drawCircle(cx, cy + 2, 12f, p)
        p.color = if (night) Color.rgb(20, 22, 26) else Color.WHITE; canvas.drawCircle(cx, cy, 7.5f, p)
        p.color = Color.rgb(37, 99, 235); canvas.drawCircle(cx, cy, 7.5f, p)
        return out
    }
}
