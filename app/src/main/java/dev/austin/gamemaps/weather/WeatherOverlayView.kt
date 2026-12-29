package dev.austin.gamemaps.weather

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import org.maplibre.android.geometry.LatLng
import org.maplibre.android.maps.MapLibreMap
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

/**
 * Live weather drawn over the map (never touchable), from [Weather.now]:
 *  - street zoom: soft cloud shadows pinned to the ground that drift with the real wind, as many
 *    as the real cloud cover (zoomed out, the satellite clouds in the map style take over);
 *  - snow flurries or rain streaks, slanted by the wind;
 *  - fog haze around the edges, and a faint blue cast at night.
 * Everything stays faint so roads, the route and the arrow read through it. [inCar] = lighter still.
 */
class WeatherOverlayView(ctx: Context, private val inCar: Boolean = false) : View(ctx) {

    var map: MapLibreMap? = null

    private var cond: Conditions? = null
    private val d = resources.displayMetrics.density
    private val rnd = Random(11)

    init { isClickable = false; isFocusable = false }

    /** Re-read [Weather] (call when the conditions, theme or settings change). */
    fun refresh() {
        val c = if (Weather.enabled) Weather.now.value else null
        if (c != cond) {
            val reseed = c?.cloudPct != cond?.cloudPct || c?.code != cond?.code
            cond = c
            if (reseed) { blobs.clear(); flakes = FloatArray(0) }
        }
        visibility = if (c == null) GONE else VISIBLE
        lastMs = 0L
        invalidate()
    }

    // --- cloud shadows, in meters east / north of an origin near the camera ---

    private class Blob(var e: Double, var n: Double, val rM: Double, val puffs: FloatArray)
    private val blobs = ArrayList<Blob>()
    private var originLat = Double.NaN
    private var originLon = 0.0
    private var shadowBmp: Bitmap? = null
    private var puffBmp: Bitmap? = null
    private val bmpPaint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG)
    private val rect = RectF()

    private fun softDot(color: Int): Bitmap {
        val s = 128
        val b = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.shader = RadialGradient(s / 2f, s / 2f, s / 2f,
            intArrayOf(color, (color and 0xFFFFFF) or (0x99 shl 24), (color and 0xFFFFFF) or (0x33 shl 24), color and 0xFFFFFF),
            floatArrayOf(0f, 0.4f, 0.75f, 1f), Shader.TileMode.CLAMP)
        Canvas(b).drawCircle(s / 2f, s / 2f, s / 2f, p)
        return b
    }

    private fun newBlob(e: Double, n: Double): Blob {
        // 3-5 overlapping puffs (dx, dy, scale) give each cloud a lumpy outline.
        val k = 3 + rnd.nextInt(3)
        val puffs = FloatArray(k * 3) { i ->
            when (i % 3) { 0, 1 -> rnd.nextFloat() * 1.2f - 0.6f; else -> 0.55f + rnd.nextFloat() * 0.5f }
        }
        return Blob(e, n, 260.0 + rnd.nextDouble() * 520.0, puffs)
    }

    private companion object {
        const val FIELD_M = 4_500.0
        /** Real wind is too slow to see at street zoom: drift faster, same direction. */
        const val WIND_BOOST = 4.0
    }

    // --- rain / snow, in screen space: x, y, speed, phase per particle ---

    private var flakes = FloatArray(0)
    private val fall = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val wash = Paint()
    private var lastMs = 0L

    override fun onDraw(c: Canvas) {
        val w = cond ?: return
        val now = SystemClock.uptimeMillis()
        val dt = if (lastMs == 0L) 0.016f else ((now - lastMs) / 1000f).coerceIn(0f, 0.1f)
        lastMs = now
        val strength = if (inCar) 0.65f else 1f
        var animate = false

        val m = map
        if (m != null && w.cloudPct >= 8) animate = drawShadows(c, m, w, dt, strength) || animate
        if (w.intensity > 0f) { drawFall(c, w, m?.cameraPosition?.bearing ?: 0.0, dt, strength); animate = true }
        if (w.sky == Conditions.Sky.FOG) drawFog(c, strength)
        if (!w.isDay) { wash.shader = null; wash.color = ((0x22 * strength).toInt() shl 24) or 0x0A1830; c.drawPaint(wash) }

        if (animate) postInvalidateOnAnimation()
    }

    /** Returns true while shadows are on screen (keep animating). */
    private fun drawShadows(c: Canvas, m: MapLibreMap, w: Conditions, dt: Float, strength: Float): Boolean {
        val cam = m.cameraPosition
        val zoom = cam.zoom
        val fade = ((zoom - 10.5) / 2.0).coerceIn(0.0, 1.0).toFloat()
        if (fade <= 0f) return false
        val target = cam.target ?: return false
        val kLat = 110_540.0
        val kLon = 111_320.0 * cos(Math.toRadians(target.latitude))
        if (originLat.isNaN() || hypot((target.latitude - originLat) * kLat, (target.longitude - originLon) * kLon) > 20_000) {
            originLat = target.latitude; originLon = target.longitude; blobs.clear()
        }
        val camE = (target.longitude - originLon) * kLon
        val camN = (target.latitude - originLat) * kLat
        // Wind blows toward (from + 180).
        val toRad = Math.toRadians(w.windFromDeg + 180)
        val speed = max(w.windKmh, 6.0) / 3.6 * WIND_BOOST
        val ve = sin(toRad) * speed; val vn = cos(toRad) * speed

        val want = (w.cloudPct / 100.0 * 22).roundToInt().coerceIn(1, 22)
        while (blobs.size < want) {
            val a = rnd.nextDouble() * 2 * Math.PI; val r = Math.sqrt(rnd.nextDouble()) * FIELD_M
            blobs += newBlob(camE + r * cos(a), camN + r * sin(a))
        }
        while (blobs.size > want) blobs.removeAt(blobs.size - 1)

        if (shadowBmp == null) shadowBmp = softDot(0xFF1E2A36.toInt())
        if (puffBmp == null) puffBmp = softDot(0xFFFFFFFF.toInt())
        val mpp = m.projection.getMetersPerPixelAtLatitude(target.latitude).takeIf { it > 0 } ?: return false
        val squash = cos(Math.toRadians(cam.tilt)).toFloat().coerceIn(0.45f, 1f)
        // Clouds hang above their shadows: offset up-screen.
        val lift = 0.55f
        val shadowA = (0.20f * fade * strength * (0.6f + 0.4f * w.cloudPct / 100f))
        val puffA = (0.16f * fade * strength)

        for (b in blobs) {
            b.e += ve * dt; b.n += vn * dt
            // Drifted out of the field: come back in on the upwind side.
            if (hypot(b.e - camE, b.n - camN) > FIELD_M) {
                val side = (rnd.nextDouble() - 0.5) * 2 * FIELD_M
                b.e = camE - sin(toRad) * FIELD_M * 0.95 + cos(toRad) * side
                b.n = camN - cos(toRad) * FIELD_M * 0.95 - sin(toRad) * side
            }
            val ll = LatLng(originLat + b.n / kLat, originLon + b.e / kLon)
            val pt = m.projection.toScreenLocation(ll)
            val rPx = (b.rM / mpp * d).toFloat()
            if (pt.x < -3 * rPx || pt.x > width + 3 * rPx || pt.y < -3 * rPx || pt.y > height + 3 * rPx) continue
            for (pass in 0..1) {
                val bmp = if (pass == 0) shadowBmp!! else puffBmp!!
                bmpPaint.alpha = ((if (pass == 0) shadowA else puffA) * 255).toInt().coerceIn(0, 255)
                val oy = if (pass == 0) 0f else -rPx * lift
                var i = 0
                while (i < b.puffs.size) {
                    val px = pt.x + b.puffs[i] * rPx
                    val py = pt.y + oy + b.puffs[i + 1] * rPx * squash
                    val r = b.puffs[i + 2] * rPx
                    rect.set(px - r, py - r * squash, px + r, py + r * squash)
                    c.drawBitmap(bmp, null, rect, bmpPaint)
                    i += 3
                }
            }
        }
        return true
    }

    private fun drawFall(c: Canvas, w: Conditions, bearing: Double, dt: Float, strength: Float) {
        val snow = w.sky == Conditions.Sky.SNOW
        val count = ((if (snow) 45 + 110 * w.intensity else 35 + 110 * w.intensity) * strength).toInt()
        if (flakes.size != count * 4) {
            flakes = FloatArray(count * 4)
            for (i in 0 until count) respawn(i, snow, anywhere = true)
        }
        // Wind's sideways push on screen, from its direction relative to the map's rotation.
        val rel = Math.toRadians(w.windFromDeg + 180 - bearing)
        val drift = (sin(rel) * min(w.windKmh, 50.0) / 50.0).toFloat()
        if (snow) {
            fall.style = Paint.Style.FILL
            fall.color = ((0xD0 * strength).toInt() shl 24) or 0xFFFFFF
        } else {
            fall.style = Paint.Style.STROKE
            fall.strokeWidth = 1.3f * d
            fall.color = ((0x55 * strength).toInt() shl 24) or 0xDCE6F0
        }
        val streak = 16 * d
        for (i in 0 until count) {
            val o = i * 4
            val v = flakes[o + 2]
            val sway = if (snow) sin((SystemClock.uptimeMillis() / 700f) + flakes[o + 3]) * 14 * d else 0f
            flakes[o + 1] += v * dt
            flakes[o] += (drift * v * (if (snow) 0.8f else 0.35f) + sway) * dt
            val x = flakes[o]; val y = flakes[o + 1]
            if (y > height + 20 * d || x < -40 * d || x > width + 40 * d) { respawn(i, snow, anywhere = false); continue }
            if (snow) {
                c.drawCircle(x, y, (1.1f + flakes[o + 3] % 1.6f) * d, fall)
            } else {
                val dx = drift * 0.35f * streak
                c.drawLine(x, y, x - dx, y - streak, fall)
            }
        }
    }

    private fun respawn(i: Int, snow: Boolean, anywhere: Boolean) {
        val o = i * 4
        flakes[o] = rnd.nextFloat() * (width + 80 * d) - 40 * d
        flakes[o + 1] = if (anywhere) rnd.nextFloat() * height else -rnd.nextFloat() * 60 * d
        flakes[o + 2] = (if (snow) 45f + rnd.nextFloat() * 55f else 620f + rnd.nextFloat() * 320f) * d
        flakes[o + 3] = rnd.nextFloat() * 6.28f
    }

    private fun drawFog(c: Canvas, strength: Float) {
        val r = hypot(width / 2f, height / 2f)
        wash.shader = RadialGradient(width / 2f, height / 2f, r,
            intArrayOf(0x14F2F5F7, 0x30F2F5F7, ((0x99 * strength).toInt() shl 24) or 0xF2F5F7),
            floatArrayOf(0.25f, 0.6f, 1f), Shader.TileMode.CLAMP)
        c.drawPaint(wash)
        wash.shader = null
    }
}
