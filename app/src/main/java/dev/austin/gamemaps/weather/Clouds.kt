package dev.austin.gamemaps.weather

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BlurMaskFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.geometry.LatLngQuad
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sinh
import kotlin.math.tan

/**
 * The real cloud picture around you: NASA GIBS GOES-East "clean infrared" tiles (free, no key,
 * a new image every 10 minutes, the Americas only). In that product cold cloud tops are dark and
 * the ground light grey, so dark pixels become white, see-through clouds with a soft shadow.
 *
 * The source is ~2 km a pixel (zoom 6), so it only reads as clouds zoomed out; the map fades it
 * away by street zoom, where [WeatherOverlayView] draws drifting cloud shadows instead.
 */
object Clouds {
    private const val Z = 6
    private const val N = 3            // tiles across (3x3 = ~1,900 km square)
    private const val TILE = 256
    private const val MAX_AGE_MS = 10 * 60_000L
    private const val RETRY_MS = 2 * 60_000L
    private const val URL_FMT = "https://gibs.earthdata.nasa.gov/wmts/epsg3857/best/" +
        "GOES-East_ABI_Band13_Clean_Infrared/default/default/GoogleMapsCompatible_Level6/%d/%d/%d.png"
    private const val USER_AGENT = "GameMapsPersonal/0.1 (personal sideload)"

    class Mosaic(val bitmap: Bitmap, val quad: LatLngQuad)

    private val _mosaic = MutableStateFlow<Mosaic?>(null)
    val mosaic: StateFlow<Mosaic?> = _mosaic

    private var centerX = -1
    private var centerY = -1
    private var atMs = 0L
    private var triedMs = 0L
    private var busy = false

    fun maybeRefresh(scope: CoroutineScope, lat: Double, lon: Double) {
        if (busy) return
        val n = 1 shl Z
        val tx = floor((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
        val latR = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val ty = floor((1 - ln(tan(latR) + 1 / kotlin.math.cos(latR)) / PI) / 2 * n).toInt().coerceIn(1, n - 2)
        val now = SystemClock.elapsedRealtime()
        val sameArea = tx == centerX && ty == centerY && _mosaic.value != null
        if (sameArea && now - atMs < MAX_AGE_MS) return
        if (now - triedMs < (if (_mosaic.value == null) 30_000 else RETRY_MS) && sameArea) return
        busy = true; triedMs = now
        scope.launch {
            val m = runCatching { build(tx, ty) }.getOrNull()
            busy = false
            if (m != null) {
                _mosaic.value = m
                centerX = tx; centerY = ty; atMs = SystemClock.elapsedRealtime()
            }
        }
    }

    private suspend fun build(cx: Int, cy: Int): Mosaic? = withContext(Dispatchers.IO) {
        val n = 1 shl Z
        val x0 = cx - N / 2; val y0 = cy - N / 2
        val tiles = (0 until N * N).map { i ->
            async {
                val x = Math.floorMod(x0 + i % N, n); val y = y0 + i / N
                runCatching { fetch(String.format(URL_FMT, Z, y, x)) }.getOrNull()
            }
        }.awaitAll()
        if (tiles.all { it == null }) return@withContext null
        val size = N * TILE
        val alpha = IntArray(size * size)
        val px = IntArray(TILE * TILE)
        tiles.forEachIndexed { i, t ->
            t ?: return@forEachIndexed
            t.getPixels(px, 0, TILE, 0, 0, TILE, TILE)
            val ox = (i % N) * TILE; val oy = (i / N) * TILE
            for (y in 0 until TILE) for (x in 0 until TILE) {
                val c = px[y * TILE + x]
                val a = cloudAlpha(Color.red(c), Color.alpha(c))
                alpha[(oy + y) * size + ox + x] = a
            }
            t.recycle()
        }
        // Fade out toward the edges of the 3x3 block so it never ends in a hard line.
        val feather = TILE * 0.6f
        for (y in 0 until size) for (x in 0 until size) {
            val e = min(min(x, size - 1 - x), min(y, size - 1 - y)) / feather
            if (e < 1f) alpha[y * size + x] = (alpha[y * size + x] * smooth(e)).toInt()
        }
        Mosaic(render(alpha, size), quad(x0, y0, n))
    }

    /** Dark (cold) = cloud. Light grey ground, and no-data (transparent) pixels, stay clear. */
    private fun cloudAlpha(v: Int, srcAlpha: Int): Int {
        if (srcAlpha < 128) return 0
        val t = ((172f - v) / (172f - 48f)).coerceIn(0f, 1f)
        return (t.pow(0.85f) * 235).toInt()
    }

    private fun smooth(t: Float) = t * t * (3 - 2 * t)

    /** White clouds with a faint grey drop shadow, so they read on the light Nordic map. */
    private fun render(alpha: IntArray, size: Int): Bitmap {
        val mask = Bitmap.createBitmap(size, size, Bitmap.Config.ALPHA_8)
        val bytes = ByteArray(size * size) { alpha[it].toByte() }
        mask.copyPixelsFromBuffer(java.nio.ByteBuffer.wrap(bytes))
        val out = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        val p = Paint(Paint.FILTER_BITMAP_FLAG)
        p.color = 0x6B3A4550
        p.maskFilter = BlurMaskFilter(4f, BlurMaskFilter.Blur.NORMAL)
        c.drawBitmap(mask, 3f, 4f, p)
        p.maskFilter = BlurMaskFilter(1.2f, BlurMaskFilter.Blur.NORMAL)
        p.color = 0xFFF7FAFC.toInt()
        c.drawBitmap(mask, 0f, 0f, p)
        mask.recycle()
        return out
    }

    private fun quad(x0: Int, y0: Int, n: Int): LatLngQuad {
        fun lon(x: Int) = x.toDouble() / n * 360 - 180
        fun lat(y: Int) = Math.toDegrees(atan(sinh(PI * (1 - 2.0 * y / n))))
        val w = lon(x0); val e = lon(x0 + N); val nLat = lat(y0); val sLat = lat(y0 + N)
        return LatLngQuad(LatLng(nLat, w), LatLng(nLat, e), LatLng(sLat, e), LatLng(sLat, w))
    }

    private fun fetch(url: String): Bitmap? {
        val conn = URL(url).openConnection() as HttpURLConnection
        conn.setRequestProperty("User-Agent", USER_AGENT)
        conn.connectTimeout = 10_000
        conn.readTimeout = 20_000
        try {
            if (conn.responseCode !in 200..299) return null
            return conn.inputStream.use { BitmapFactory.decodeStream(it) }
        } finally {
            conn.disconnect()
        }
    }
}
