package dev.austin.gamemaps.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.Shader
import android.graphics.Typeface
import android.util.AttributeSet
import android.view.View
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.sin
import kotlin.random.Random

/**
 * Drawn over the map tiles (never touchable): a dark vignette for City,
 * paper grain + burnt edges for Frontier, frosted edges for Nordic, stars for Space, petals for Samurai.
 */
class MapOverlayView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null,
) : View(ctx, attrs) {

    private var theme: MapTheme = MapTheme.CITY
    private val edge = Paint()
    private val grain = Paint()

    init {
        isClickable = false
        isFocusable = false
    }

    fun setTheme(t: MapTheme) {
        theme = t
        grain.shader = when (t.overlay) {
            Overlay.PARCHMENT -> noiseShader(0xFF5A3E20.toInt(), 46, fibers = true)
            Overlay.FROST -> noiseShader(Color.WHITE, 26, fibers = false)
            Overlay.VIGNETTE -> null
            Overlay.SCANLINES -> lineShader(0xFF000000.toInt(), 0x2A, every = 3, grid = false)
            Overlay.DUST -> noiseShader(0xFF2A1A0C.toInt(), 70, fibers = true)
            Overlay.STARS -> null
            Overlay.RICE_PAPER -> noiseShader(0xFF7A6A4E.toInt(), 30, fibers = true)
            Overlay.GRID -> lineShader(0xFF8FF0A0.toInt(), 0x16, every = (48 * resources.displayMetrics.density).toInt(), grid = true)
        }
        rebuildEdge()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) = rebuildEdge()

    private fun rebuildEdge() {
        if (width == 0 || height == 0) return
        val r = hypot(width / 2f, height / 2f)
        val (colors, stops) = when (theme.overlay) {
            Overlay.VIGNETTE -> intArrayOf(0, 0, 0x55000000, 0x99000000.toInt()) to floatArrayOf(0f, 0.55f, 0.85f, 1f)
            Overlay.PARCHMENT -> intArrayOf(0, 0x14704A20, 0x6650320F, 0xCC2E1C08.toInt()) to floatArrayOf(0f, 0.5f, 0.82f, 1f)
            Overlay.FROST -> intArrayOf(0, 0x10F4F8FA, 0x88EEF3F6.toInt(), 0xEEF8FBFC.toInt()) to floatArrayOf(0f, 0.55f, 0.84f, 1f)
            // Deep navy edge with a magenta cast.
            Overlay.SCANLINES -> intArrayOf(0, 0x1407081A, 0x662A0A40, 0xCC07081A.toInt()) to floatArrayOf(0f, 0.5f, 0.82f, 1f)
            // Burnt, sooty edges.
            Overlay.DUST -> intArrayOf(0, 0x22301E0C, 0x88301E0C.toInt(), 0xDD1A1007.toInt()) to floatArrayOf(0f, 0.5f, 0.82f, 1f)
            // Deep space closing in, with a little blue in it.
            Overlay.STARS -> intArrayOf(0, 0x1004060C, 0x88040814.toInt(), 0xE602030A.toInt()) to floatArrayOf(0f, 0.5f, 0.84f, 1f)
            // Diluted ink wash around the page.
            Overlay.RICE_PAPER -> intArrayOf(0, 0x0A3A332B, 0x333A332B, 0x883A332B.toInt()) to floatArrayOf(0f, 0.55f, 0.86f, 1f)
            // Night-vision falloff.
            Overlay.GRID -> intArrayOf(0, 0x10050A06, 0x77050A06, 0xDD020503.toInt()) to floatArrayOf(0f, 0.5f, 0.84f, 1f)
        }
        edge.shader = RadialGradient(width / 2f, height / 2f, r, colors, stops, Shader.TileMode.CLAMP)
        scatter()
    }

    /** Star specks (Space) or drifting blossom petals (Samurai): only near the edges, so the road stays clear. */
    private class Bit(val x: Float, val y: Float, val size: Float, val turn: Float, val color: Int)
    private var bits: List<Bit> = emptyList()
    private val ink = Paint(Paint.ANTI_ALIAS_FLAG)
    private val petal = Path().apply { // unit petal with the notch cherry petals have
        moveTo(0f, 1f); cubicTo(-0.9f, 0.4f, -0.7f, -0.8f, -0.18f, -1f); lineTo(0f, -0.72f); lineTo(0.18f, -1f)
        cubicTo(0.7f, -0.8f, 0.9f, 0.4f, 0f, 1f); close()
    }

    private fun scatter() {
        val stars = theme.overlay == Overlay.STARS
        if (!stars && theme.overlay != Overlay.RICE_PAPER) { bits = emptyList(); return }
        val rnd = Random(11)
        val dp = resources.displayMetrics.density
        bits = List(if (stars) 260 else 30) {
            val x = rnd.nextFloat(); val y = rnd.nextFloat()
            // 0 in the middle of the screen, 1 at its edges.
            val out = maxOf(kotlin.math.abs(x - 0.5f), kotlin.math.abs(y - 0.5f)) * 2
            val fade = ((out - 0.45f) / 0.55f).coerceIn(0f, 1f)
            val k = rnd.nextFloat()
            val alpha = (fade * (if (stars) 60 + 170 * k else 215f)).toInt()
            val color = when { !stars -> 0xF2A7B5; k > 0.93f -> 0xFFC38A; k > 0.7f -> 0x9FD4FF; else -> 0xFFFFFF }
            Bit(x * width, y * height, dp * (if (stars) 0.4f + 0.9f * k * k else 5f + 4f * k), rnd.nextFloat() * 360, (alpha shl 24) or color)
        }.filter { it.color ushr 24 > 8 }
    }

    override fun onDraw(c: Canvas) {
        if (grain.shader != null) c.drawPaint(grain)
        c.drawPaint(edge)
        for (b in bits) {
            ink.color = b.color
            if (theme.overlay == Overlay.STARS) c.drawCircle(b.x, b.y, b.size, ink)
            else { c.save(); c.translate(b.x, b.y); c.rotate(b.turn); c.scale(b.size, b.size); c.drawPath(petal, ink); c.restore() }
        }
    }

    /** Tileable horizontal scanlines (every [every] px), or a square grid with faint scanlines. */
    private fun lineShader(color: Int, alpha: Int, every: Int, grid: Boolean): Shader {
        val n = if (grid) every else every * 2
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint().apply { this.color = (alpha shl 24) or (color and 0xFFFFFF); strokeWidth = 1f }
        if (grid) {
            c.drawLine(0f, 0.5f, n.toFloat(), 0.5f, p)
            c.drawLine(0.5f, 0f, 0.5f, n.toFloat(), p)
            p.color = (alpha / 3 shl 24) or (color and 0xFFFFFF)
            var y = 3f
            while (y < n) { c.drawLine(0f, y, n.toFloat(), y, p); y += 3f }
        } else {
            var y = 0f
            while (y < n) { c.drawLine(0f, y + 0.5f, n.toFloat(), y + 0.5f, p); y += every }
        }
        return BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    /** Tileable speckle texture; [maxAlpha] keeps it subtle. */
    private fun noiseShader(color: Int, maxAlpha: Int, fibers: Boolean): Shader {
        val n = 160
        val bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888)
        val rnd = Random(7)
        val px = IntArray(n * n) {
            val a = (rnd.nextFloat() * rnd.nextFloat() * maxAlpha).toInt()
            (a shl 24) or (color and 0xFFFFFF)
        }
        bmp.setPixels(px, 0, n, 0, 0, n, n)
        if (fibers) {
            // A few faint paper fibers.
            val c = Canvas(bmp)
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = (22 shl 24) or (color and 0xFFFFFF); strokeWidth = 1f; style = Paint.Style.STROKE
            }
            repeat(14) {
                val x = rnd.nextFloat() * n; val y = rnd.nextFloat() * n
                val a = rnd.nextFloat() * 6.28f; val l = 8 + rnd.nextFloat() * 22
                c.drawLine(x, y, x + l * cos(a), y + l * sin(a), p)
            }
        }
        return BitmapShader(bmp, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }
}

/**
 * Heading widget. ROSE (Frontier): an inked compass rose that turns with the map.
 * BAR (Nordic): a horizontal strip of bearings with a marker toward the destination.
 */
class CompassView @JvmOverloads constructor(
    ctx: Context, attrs: AttributeSet? = null,
) : View(ctx, attrs) {

    private var theme: MapTheme = MapTheme.CITY
    private var heading = 0f
    private var mapBearing = 0f
    private var destBearing: Float? = null
    private val d = resources.displayMetrics.density
    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }

    fun setTheme(t: MapTheme) {
        theme = t
        visibility = if (t.compass == Compass.NONE) GONE else VISIBLE
        text.typeface = Typeface.create(if (t.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        requestLayout(); invalidate()
    }

    private var weather: String? = null

    /** Live weather line under the strip ("28° · LIGHT SNOW"); null hides it. */
    fun setWeather(line: String?) {
        if (line == weather) return
        val resize = (line == null) != (weather == null)
        weather = line
        if (resize) requestLayout()
        invalidate()
    }

    /** [heading] = way you're facing; [mapBearing] = map rotation; [dest] = bearing to destination. */
    fun update(heading: Float, mapBearing: Float, dest: Float?) {
        this.heading = heading; this.mapBearing = mapBearing; destBearing = dest
        invalidate()
    }

    override fun onMeasure(wSpec: Int, hSpec: Int) {
        when (theme.compass) {
            Compass.BAR -> setMeasuredDimension(MeasureSpec.getSize(wSpec), ((38 + if (weather != null) 18 else 0) * d).toInt())
            Compass.ROSE -> setMeasuredDimension((76 * d).toInt(), (76 * d).toInt())
            Compass.NONE -> setMeasuredDimension(0, 0)
        }
    }

    override fun onDraw(c: Canvas) {
        when (theme.compass) {
            Compass.BAR -> drawBar(c)
            Compass.ROSE -> drawRose(c)
            Compass.NONE -> Unit
        }
    }

    private fun drawBar(c: Canvas) {
        val w = width.toFloat(); val h = 38 * d; val mid = h / 2f
        weather?.let { line ->
            text.textSize = 11 * d
            text.letterSpacing = 0.16f
            text.color = (0xCC shl 24) or (theme.hud.text and 0xFFFFFF)
            c.drawText(line, w / 2, h + 12 * d, text)
        }
        val gold = theme.hud.cardStroke or 0xFF000000.toInt()
        // Strip that fades out at both ends.
        p.style = Paint.Style.FILL
        p.shader = LinearGradient(0f, 0f, w, 0f,
            intArrayOf(0, (theme.hud.card and 0xFFFFFF) or (0xD9 shl 24), (theme.hud.card and 0xFFFFFF) or (0xD9 shl 24), 0),
            floatArrayOf(0f, 0.18f, 0.82f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 4 * d, w, h - 4 * d, p)
        p.shader = LinearGradient(0f, 0f, w, 0f,
            intArrayOf(0, gold, gold, 0), floatArrayOf(0f, 0.25f, 0.75f, 1f), Shader.TileMode.CLAMP)
        c.drawRect(0f, 4 * d, w, 5 * d, p)
        c.drawRect(0f, h - 5 * d, w, h - 4 * d, p)
        p.shader = null

        val span = 160f                 // degrees shown across the strip
        val pxPerDeg = w / span
        fun xFor(bearing: Float): Float {
            var delta = (bearing - heading) % 360f
            if (delta > 180) delta -= 360; if (delta < -180) delta += 360
            return w / 2 + delta * pxPerDeg
        }
        fun fade(x: Float) = (255 * (1 - abs(x - w / 2) / (w / 2)).coerceIn(0f, 1f) * 1.4f).toInt().coerceAtMost(255)

        text.textSize = 15 * d
        text.letterSpacing = 0.1f
        p.strokeWidth = 1.2f * d
        var b = 0
        while (b < 360) {
            val x = xFor(b.toFloat())
            if (x in 0f..w) {
                val a = fade(x)
                val label = when (b) { 0 -> "N"; 90 -> "E"; 180 -> "S"; 270 -> "W"; else -> null }
                if (label != null) {
                    text.color = (a shl 24) or (theme.hud.text and 0xFFFFFF)
                    c.drawText(label, x, mid - (text.fontMetrics.ascent + text.fontMetrics.descent) / 2, text)
                } else {
                    p.color = ((a * 0.75f).toInt() shl 24) or (theme.hud.text and 0xFFFFFF)
                    val len = if (b % 45 == 0) 7 * d else 3.5f * d
                    c.drawLine(x, mid - len, x, mid + len, p)
                }
            }
            b += 15
        }
        destBearing?.let { db ->
            val x = xFor(db).coerceIn(10 * d, w - 10 * d)
            val m = 6 * d
            val tri = Path().apply { moveTo(x - m, 6 * d); lineTo(x + m, 6 * d); lineTo(x, 6 * d + m * 1.5f); close() }
            p.color = theme.accent; p.style = Paint.Style.FILL
            c.drawPath(tri, p)
        }
    }

    private fun drawRose(c: Canvas) {
        val cx = width / 2f; val cy = height / 2f
        val r = width / 2f - 3 * d
        val ink = theme.hud.cardStroke or 0xFF000000.toInt()
        p.style = Paint.Style.FILL; p.shader = null
        p.color = theme.hud.card
        c.drawCircle(cx, cy, r, p)
        p.style = Paint.Style.STROKE; p.color = ink
        p.strokeWidth = 2 * d; c.drawCircle(cx, cy, r, p)
        p.strokeWidth = 0.8f * d; c.drawCircle(cx, cy, r - 4 * d, p)

        c.save()
        c.rotate(-mapBearing, cx, cy)
        // Minor points, then major points; north tip in red.
        p.style = Paint.Style.FILL
        p.color = (0x99 shl 24) or (ink and 0xFFFFFF)
        c.drawPath(ThemeArt.star(cx, cy, r * 0.55f, r * 0.12f, 4, 45f), p)
        p.color = ink
        c.drawPath(ThemeArt.star(cx, cy, r * 0.62f, r * 0.14f, 4), p)
        val north = Path().apply {
            moveTo(cx, cy - r * 0.62f); lineTo(cx + r * 0.14f, cy - r * 0.14f); lineTo(cx - r * 0.14f, cy - r * 0.14f); close()
        }
        p.color = theme.accent
        c.drawPath(north, p)
        text.textSize = 11 * d; text.color = ink; text.letterSpacing = 0f
        c.drawText("N", cx, cy - r * 0.66f, text)
        c.restore()

        destBearing?.let { db ->
            val a = Math.toRadians((db - mapBearing - 90).toDouble())
            val rr = r - 2 * d
            p.color = theme.accent; p.style = Paint.Style.FILL
            c.drawCircle(cx + (rr * cos(a)).toFloat(), cy + (rr * sin(a)).toFloat(), max(3.5f * d, 3f), p)
        }
    }
}
