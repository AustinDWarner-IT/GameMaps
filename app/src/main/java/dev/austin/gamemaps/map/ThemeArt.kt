package dev.austin.gamemaps.map

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import kotlin.math.cos
import kotlin.math.sin

/**
 * Original, code-drawn map art for each theme: POI markers, destination marker, player arrow.
 * Glyphs are drawn in a unit box (-1..1) so every frame style can reuse them.
 */
object ThemeArt {

    /** Marker category -> OpenMapTiles `poi` classes it covers. */
    val POI_CATEGORIES: Map<String, List<String>> = linkedMapOf(
        "fuel" to listOf("fuel"),
        "food" to listOf("restaurant", "fast_food", "cafe", "bakery", "ice_cream"),
        "bar" to listOf("bar", "beer"),
        "shop" to listOf("grocery", "shop", "clothing_store", "alcohol_shop"),
        "hotel" to listOf("lodging"),
        "bank" to listOf("bank", "atm"),
        "medical" to listOf("hospital", "pharmacy"),
        "police" to listOf("police"),
        "sight" to listOf("museum", "attraction", "monument", "theatre"),
        "train" to listOf("railway"),
        "parking" to listOf("parking"),
    )

    /** City "blip" fill per category. */
    private val BLIP_COLORS = mapOf(
        "fuel" to 0xFFF2A541, "food" to 0xFFE85D75, "bar" to 0xFFB65CF0, "shop" to 0xFF3FA9E0,
        "hotel" to 0xFF6C7CFF, "bank" to 0xFF3DBE7E, "medical" to 0xFFE94B4B, "police" to 0xFF2F6FE8,
        "sight" to 0xFFE6B422, "train" to 0xFF7D8794, "parking" to 0xFF2F6FE8,
    ).mapValues { it.value.toInt() }

    fun poiIcons(theme: MapTheme, density: Float): Map<String, Bitmap> =
        POI_CATEGORIES.keys.associate { "poi-$it" to poiIcon(theme, it, density) }

    private fun poiIcon(theme: MapTheme, cat: String, density: Float): Bitmap {
        val size = (30 * density).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val cx = size / 2f
        val cy = size / 2f
        val r = size / 2f - 2 * density
        val fill = Paint(Paint.ANTI_ALIAS_FLAG)
        val line = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }

        when (theme.iconFrame) {
            IconFrame.BLIP -> {
                fill.color = BLIP_COLORS.getValue(cat)
                c.drawCircle(cx, cy, r, fill)
                line.color = theme.iconOutline; line.strokeWidth = 1.6f * density
                c.drawCircle(cx, cy, r, line)
            }
            IconFrame.STAMP -> {
                // Hand-inked stamp: paper disc, heavy outer ring, thin inner ring, slight tilt.
                c.rotate(-8f, cx, cy)
                fill.color = theme.iconFill
                c.drawCircle(cx, cy, r, fill)
                line.color = theme.iconOutline
                line.strokeWidth = 2.2f * density
                c.drawCircle(cx, cy, r - 1f * density, line)
                line.strokeWidth = 0.8f * density
                c.drawCircle(cx, cy, r - 3.6f * density, line)
            }
            IconFrame.HEX -> {
                // Neon hexagon: dark glass with a glowing rim.
                val hex = poly(cx, cy, r, 6, 30f)
                fill.color = theme.iconFill
                c.drawPath(hex, fill)
                line.color = (0x55 shl 24) or (theme.iconOutline and 0xFFFFFF); line.strokeWidth = 4f * density
                c.drawPath(hex, line)
                line.color = theme.iconOutline; line.strokeWidth = 1.4f * density
                c.drawPath(hex, line)
            }
            IconFrame.PLATE -> {
                // Rusted metal plate with bolts.
                val rect = android.graphics.RectF(cx - r * 0.9f, cy - r * 0.9f, cx + r * 0.9f, cy + r * 0.9f)
                fill.color = theme.iconFill
                c.drawRoundRect(rect, 3 * density, 3 * density, fill)
                line.color = theme.iconOutline; line.strokeWidth = 1.8f * density
                c.drawRoundRect(rect, 3 * density, 3 * density, line)
                fill.color = (0xAA shl 24) or (theme.iconOutline and 0xFFFFFF)
                val b = r * 0.68f
                for ((bx, by) in listOf(-b to -b, b to -b, -b to b, b to b)) c.drawCircle(cx + bx, cy + by, 1.3f * density, fill)
            }
            IconFrame.BRACKET -> {
                // Target box: dark square with corner brackets.
                val h = r * 0.88f
                fill.color = theme.iconFill
                c.drawRect(cx - h, cy - h, cx + h, cy + h, fill)
                line.color = theme.iconOutline; line.strokeWidth = 1.8f * density
                line.strokeCap = Paint.Cap.SQUARE
                val k = h * 0.45f
                for (sx in listOf(-1f, 1f)) for (sy in listOf(-1f, 1f)) {
                    c.drawLine(cx + sx * h, cy + sy * h, cx + sx * (h - k), cy + sy * h, line)
                    c.drawLine(cx + sx * h, cy + sy * h, cx + sx * h, cy + sy * (h - k), line)
                }
            }
            IconFrame.ORBIT -> {
                // A little world: dark disc, thin rim, and a tilted orbit with a moon on it.
                fill.color = theme.iconFill
                c.drawCircle(cx, cy, r * 0.84f, fill)
                line.color = theme.iconOutline; line.strokeWidth = 1.2f * density
                c.drawCircle(cx, cy, r * 0.84f, line)
                line.color = (0x88 shl 24) or (theme.iconOutline and 0xFFFFFF); line.strokeWidth = 1f * density
                c.save(); c.rotate(-28f, cx, cy)
                val orbit = android.graphics.RectF(cx - r, cy - r * 0.94f, cx + r, cy + r * 0.94f)
                // Left open where the moon trails off, so it reads as motion.
                c.drawArc(orbit, 20f, 250f, false, line)
                fill.color = 0xFFFF9F45.toInt()
                c.drawCircle(cx + r * 0.94f, cy + r * 0.3f, 2.3f * density, fill)
                c.restore()
            }
            IconFrame.SEAL -> {
                // Red name seal: carved square with slightly uneven edges and a thin carved border.
                val h = r * 0.9f
                val seal = Path().apply {
                    moveTo(cx - h, cy - h * 0.94f); lineTo(cx - h * 0.2f, cy - h); lineTo(cx + h * 0.96f, cy - h * 0.95f)
                    lineTo(cx + h, cy + h * 0.1f); lineTo(cx + h * 0.95f, cy + h); lineTo(cx + h * 0.1f, cy + h * 0.95f)
                    lineTo(cx - h * 0.95f, cy + h); lineTo(cx - h * 0.96f, cy); close()
                }
                fill.color = theme.iconFill
                fill.pathEffect = android.graphics.CornerPathEffect(3 * density)
                c.drawPath(seal, fill)
                fill.pathEffect = null
                line.color = (0xCC shl 24) or (theme.iconOutline and 0xFFFFFF); line.strokeWidth = 1f * density
                val b = h * 0.78f
                c.drawRoundRect(android.graphics.RectF(cx - b, cy - b, cx + b, cy + b), 2 * density, 2 * density, line)
            }
            IconFrame.DIAMOND -> {
                val d = Path().apply {
                    moveTo(cx, cy - r); lineTo(cx + r, cy); lineTo(cx, cy + r); lineTo(cx - r, cy); close()
                }
                fill.color = theme.iconFill
                c.drawPath(d, fill)
                line.color = theme.iconOutline; line.strokeWidth = 1.4f * density
                c.drawPath(d, line)
            }
        }
        val glyphR = when (theme.iconFrame) {
            IconFrame.BLIP -> r * 0.58f
            IconFrame.STAMP -> r * 0.5f
            IconFrame.DIAMOND -> r * 0.44f
            IconFrame.HEX -> r * 0.5f
            IconFrame.PLATE -> r * 0.52f
            IconFrame.BRACKET -> r * 0.5f
            IconFrame.ORBIT -> r * 0.48f
            IconFrame.SEAL -> r * 0.48f
        }
        val weight = if (theme.iconFrame == IconFrame.DIAMOND) 1.3f else 1.8f
        drawGlyph(c, cat, cx, cy, glyphR, theme.iconGlyph, weight * density, theme.hud.serif)
        return bmp
    }

    /** Category symbol, centered at (cx, cy) inside radius r. */
    private fun drawGlyph(c: Canvas, cat: String, cx: Float, cy: Float, r: Float, color: Int, sw: Float, serif: Boolean) {
        val s = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; style = Paint.Style.STROKE; strokeWidth = sw
            strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND
        }
        val f = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        fun x(u: Float) = cx + u * r
        fun y(v: Float) = cy + v * r
        fun text(t: String) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color; textAlign = Paint.Align.CENTER; textSize = r * 1.9f
                typeface = Typeface.create(if (serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
            }
            val fm = p.fontMetrics
            c.drawText(t, cx, cy - (fm.ascent + fm.descent) / 2f, p)
        }
        when (cat) {
            "fuel" -> {
                c.drawRoundRect(RectF(x(-0.6f), y(-0.75f), x(0.2f), y(0.8f)), sw, sw, s)
                c.drawRect(RectF(x(-0.42f), y(-0.55f), x(0.02f), y(-0.15f)), f)
                val hose = Path().apply {
                    moveTo(x(0.2f), y(-0.3f)); lineTo(x(0.55f), y(-0.05f))
                    lineTo(x(0.55f), y(0.5f)); lineTo(x(0.75f), y(0.5f)); lineTo(x(0.75f), y(-0.45f))
                }
                c.drawPath(hose, s)
            }
            "food" -> {
                c.drawLine(x(-0.4f), y(-0.8f), x(-0.4f), y(0.8f), s)
                for (u in listOf(-0.65f, -0.15f)) c.drawLine(x(u), y(-0.8f), x(u), y(-0.3f), s)
                c.drawArc(RectF(x(-0.65f), y(-0.55f), x(-0.15f), y(-0.05f)), 0f, 180f, false, s)
                c.drawLine(x(0.45f), y(-0.1f), x(0.45f), y(0.8f), s)
                c.drawOval(RectF(x(0.2f), y(-0.8f), x(0.7f), y(0.05f)), f)
            }
            "bar" -> {
                val glass = Path().apply {
                    moveTo(x(-0.7f), y(-0.65f)); lineTo(x(0.7f), y(-0.65f)); lineTo(x(0f), y(0.1f)); close()
                }
                c.drawPath(glass, f)
                c.drawLine(x(0f), y(0.1f), x(0f), y(0.7f), s)
                c.drawLine(x(-0.4f), y(0.75f), x(0.4f), y(0.75f), s)
            }
            "shop" -> { // shopping cart
                val cart = Path().apply {
                    moveTo(x(-0.9f), y(-0.65f)); lineTo(x(-0.62f), y(-0.65f)); lineTo(x(-0.38f), y(0.3f))
                    lineTo(x(0.58f), y(0.3f)); lineTo(x(0.82f), y(-0.38f)); lineTo(x(-0.52f), y(-0.38f))
                }
                c.drawPath(cart, s)
                c.drawLine(x(-0.45f), y(-0.04f), x(0.7f), y(-0.04f), s)
                c.drawCircle(x(-0.25f), y(0.65f), r * 0.15f, f)
                c.drawCircle(x(0.48f), y(0.65f), r * 0.15f, f)
            }
            "hotel" -> {
                c.drawLine(x(-0.8f), y(-0.55f), x(-0.8f), y(0.7f), s)
                c.drawRect(RectF(x(-0.8f), y(0.05f), x(0.8f), y(0.4f)), f)
                c.drawLine(x(0.8f), y(0.05f), x(0.8f), y(0.7f), s)
                c.drawCircle(x(-0.45f), y(-0.2f), r * 0.2f, f)
                c.drawRoundRect(RectF(x(-0.15f), y(-0.35f), x(0.8f), y(0.05f)), sw, sw, f)
            }
            "bank" -> text("$")
            "parking" -> text("P")
            "medical" -> {
                val w = 0.28f
                c.drawRect(RectF(x(-w), y(-0.75f), x(w), y(0.75f)), f)
                c.drawRect(RectF(x(-0.75f), y(-w), x(0.75f), y(w)), f)
            }
            "police" -> {
                val shield = Path().apply {
                    moveTo(x(0f), y(-0.85f)); lineTo(x(0.7f), y(-0.55f)); lineTo(x(0.6f), y(0.25f))
                    quadTo(x(0.35f), y(0.65f), x(0f), y(0.85f))
                    quadTo(x(-0.35f), y(0.65f), x(-0.6f), y(0.25f)); lineTo(x(-0.7f), y(-0.55f)); close()
                }
                c.drawPath(shield, s)
                c.drawCircle(x(0f), y(-0.05f), r * 0.22f, f)
            }
            "sight" -> c.drawPath(star(cx, cy, r * 0.9f, r * 0.4f, 5), f)
            "train" -> {
                c.drawRoundRect(RectF(x(-0.55f), y(-0.8f), x(0.55f), y(0.45f)), r * 0.25f, r * 0.25f, s)
                c.drawLine(x(-0.55f), y(-0.2f), x(0.55f), y(-0.2f), s)
                c.drawCircle(x(-0.28f), y(0.15f), r * 0.1f, f)
                c.drawCircle(x(0.28f), y(0.15f), r * 0.1f, f)
                c.drawLine(x(-0.4f), y(0.5f), x(-0.65f), y(0.85f), s)
                c.drawLine(x(0.4f), y(0.5f), x(0.65f), y(0.85f), s)
            }
        }
    }

    fun star(cx: Float, cy: Float, outer: Float, inner: Float, points: Int, rotDeg: Float = 0f): Path =
        Path().apply {
            for (i in 0 until points * 2) {
                val rad = if (i % 2 == 0) outer else inner
                val a = Math.toRadians((rotDeg - 90 + i * 180.0 / points)).toFloat()
                val px = cx + rad * cos(a)
                val py = cy + rad * sin(a)
                if (i == 0) moveTo(px, py) else lineTo(px, py)
            }
            close()
        }

    /** Regular polygon path (hexagon, diamond...). */
    fun poly(cx: Float, cy: Float, r: Float, sides: Int, rotDeg: Float): Path = Path().apply {
        for (i in 0 until sides) {
            val a = Math.toRadians(rotDeg + i * 360.0 / sides - 90.0)
            val x = cx + r * kotlin.math.cos(a).toFloat(); val y = cy + r * kotlin.math.sin(a).toFloat()
            if (i == 0) moveTo(x, y) else lineTo(x, y)
        }
        close()
    }

    /** Where the car is parked: a "P" sign in the theme's card and accent colors, with a soft glow. */
    fun parked(theme: MapTheme, density: Float): Bitmap {
        val size = (46 * density).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val pad = 6 * density
        val box = android.graphics.RectF(pad, pad, size - pad, size - pad)
        val r = (theme.hud.radiusDp.coerceIn(3f, 10f)) * density
        // Glow, plate, border, letter.
        p.color = (theme.accent and 0x00FFFFFF) or 0x44000000
        c.drawRoundRect(android.graphics.RectF(pad / 3, pad / 3, size - pad / 3, size - pad / 3), r * 1.6f, r * 1.6f, p)
        p.color = theme.hud.card or 0xFF000000.toInt()
        c.drawRoundRect(box, r, r, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * density; p.color = theme.accent
        c.drawRoundRect(box, r, r, p)
        p.style = Paint.Style.FILL
        p.typeface = android.graphics.Typeface.create(
            if (theme.hud.serif) android.graphics.Typeface.SERIF else android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER; p.textSize = 22 * density
        c.drawText("P", size / 2f, size / 2f - (p.descent() + p.ascent()) / 2f, p)
        return bmp
    }

    /** A little traffic light on a post. Same in every theme, so it's recognized at a glance. */
    fun trafficLight(density: Float): Bitmap {
        val w = 22 * density; val h = 50 * density
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val cx = w / 2
        p.color = 0xFF8A9199.toInt()
        c.drawRect(cx - 1.5f * density, 38 * density, cx + 1.5f * density, h, p)
        val box = android.graphics.RectF(3 * density, 1.5f * density, w - 3 * density, 39 * density)
        p.color = 0xFF16181B.toInt(); c.drawRoundRect(box, 5 * density, 5 * density, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 1.5f * density; p.color = 0xFFF2F2F2.toInt()
        c.drawRoundRect(box, 5 * density, 5 * density, p)
        p.style = Paint.Style.FILL
        listOf(0xFFFF4B4B, 0xFFFFC928, 0xFF35D06A).forEachIndexed { i, color ->
            p.color = color.toInt()
            c.drawCircle(cx, (9 + i * 11.2f) * density, 4.2f * density, p)
        }
        return bmp
    }

    /** A stop sign on a post. */
    fun stopSign(density: Float): Bitmap {
        val w = 32 * density; val h = 46 * density
        val bmp = Bitmap.createBitmap(w.toInt(), h.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val cx = w / 2; val cy = 16 * density
        p.color = 0xFF8A9199.toInt()
        c.drawRect(cx - 1.5f * density, cy, cx + 1.5f * density, h, p)
        p.color = 0xFFFFFFFF.toInt(); c.drawPath(poly(cx, cy, 16 * density, 8, 22.5f), p)
        p.color = 0xFFC8202B.toInt(); c.drawPath(poly(cx, cy, 14 * density, 8, 22.5f), p)
        p.color = 0xFFFFFFFF.toInt()
        p.typeface = android.graphics.Typeface.create(android.graphics.Typeface.SANS_SERIF, android.graphics.Typeface.BOLD)
        p.textAlign = Paint.Align.CENTER; p.textSize = 9 * density
        c.drawText("STOP", cx, cy - (p.descent() + p.ascent()) / 2f, p)
        return bmp
    }

    /** License plate camera: a security camera in a violet ring (red and amber mean trouble on the road). */
    fun plateCamera(density: Float): Bitmap {
        val size = 34 * density
        val bmp = Bitmap.createBitmap(size.toInt(), size.toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val m = size / 2
        fun u(v: Float) = v * density
        p.color = 0xFF9B7BFF.toInt(); c.drawCircle(m, m, u(16f), p)
        p.color = 0xFF17141F.toInt(); c.drawCircle(m, m, u(13.4f), p)
        p.color = 0xFFFFFFFF.toInt()
        // Wall mount and arm, then the body tipped down toward the road, with its lens.
        c.drawRect(m - u(8.5f), m + u(0.5f), m - u(6.3f), m + u(8f), p)
        c.drawRect(m - u(7f), m + u(3.6f), m - u(0.5f), m + u(5.6f), p)
        c.drawRect(m - u(2.4f), m, m - u(0.3f), m + u(5.6f), p)
        c.save()
        c.rotate(14f, m, m - u(2.5f))
        c.drawRoundRect(android.graphics.RectF(m - u(8.5f), m - u(6.3f), m + u(5.5f), m + u(1.3f)), u(1.8f), u(1.8f), p)
        c.drawRect(m + u(5f), m - u(4.6f), m + u(8.4f), m - u(0.4f), p)
        p.color = 0xFF9B7BFF.toInt(); c.drawCircle(m + u(2f), m - u(2.5f), u(1.7f), p)
        c.restore()
        return bmp
    }

    /**
     * Road incident marker: the theme's card color with a ring that says how bad it is
     * (red for closures, crashes, hazards and bad weather; amber for work zones and stalled cars).
     */
    fun incident(theme: MapTheme, kind: dev.austin.gamemaps.nav.IncidentKind, density: Float): Bitmap =
        badge(theme, if (kind.severe) 0xFFE5393B.toInt() else 0xFFFFA726.toInt(), kind.glyph, density)

    /** Weather waiting for you there: like the incident markers, with a sky blue ring. */
    fun weather(theme: MapTheme, kind: dev.austin.gamemaps.weather.WeatherKind, density: Float): Bitmap =
        badge(theme, 0xFF4FA8FF.toInt(), kind.glyph, density)

    private fun badge(theme: MapTheme, ring: Int, glyph: String, density: Float): Bitmap {
        val size = (42 * density).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        val cx = size / 2f; val cy = size / 2f
        // Soft glow, plate, ring, glyph.
        p.color = (ring and 0x00FFFFFF) or 0x55000000
        c.drawCircle(cx, cy, size / 2f, p)
        p.color = theme.hud.card or 0xFF000000.toInt()
        c.drawCircle(cx, cy, size / 2f - 5 * density, p)
        p.style = Paint.Style.STROKE; p.strokeWidth = 2.5f * density; p.color = ring
        c.drawCircle(cx, cy, size / 2f - 5 * density, p)
        p.style = Paint.Style.FILL; p.color = 0xFFFFFFFF.toInt()
        p.textAlign = Paint.Align.CENTER; p.textSize = 17 * density
        c.drawText(glyph, cx, cy - (p.descent() + p.ascent()) / 2f, p)
        return bmp
    }

    /** Where you're going: purple waypoint blip / inked red X / gold quest marker. */
    fun destination(theme: MapTheme, density: Float): Bitmap {
        val size = (44 * density).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val m = size / 2f
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        when (theme) {
            MapTheme.CITY -> {
                p.color = 0xFF111111.toInt(); c.drawCircle(m, m, m - 2 * density, p)
                p.color = theme.accent; c.drawCircle(m, m, m - 4.5f * density, p)
                p.color = 0xFFFFFFFF.toInt()
                c.drawPath(star(m, m, m * 0.5f, m * 0.22f, 5), p)
            }
            MapTheme.FRONTIER -> {
                p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
                val a = m * 0.55f
                for ((col, w) in listOf(0xFFF3E7C9.toInt() to 9f, 0xFF9B1C17.toInt() to 5.5f)) {
                    p.color = col; p.strokeWidth = w * density
                    c.drawLine(m - a, m - a, m + a, m + a, p)
                    c.drawLine(m + a, m - a * 0.9f, m - a * 1.05f, m + a, p)
                }
            }
            MapTheme.NEON -> {
                // Glowing diamond with a hot core.
                val dm = poly(m, m, m * 0.78f, 4, 0f)
                p.style = Paint.Style.STROKE; p.strokeJoin = Paint.Join.ROUND
                p.color = 0x55FF4FD8; p.strokeWidth = 8 * density; c.drawPath(dm, p)
                p.color = theme.accent; p.strokeWidth = 3 * density; c.drawPath(dm, p)
                p.style = Paint.Style.FILL; p.color = 0xFF3EF2FF.toInt()
                c.drawCircle(m, m, m * 0.2f, p)
            }
            MapTheme.WASTELAND -> {
                // Hazard triangle with "!".
                val tri = Path().apply { moveTo(m, m * 0.18f); lineTo(m * 1.84f, m * 1.7f); lineTo(m * 0.16f, m * 1.7f); close() }
                p.style = Paint.Style.FILL; p.color = theme.accent; c.drawPath(tri, p)
                p.style = Paint.Style.STROKE; p.strokeWidth = 3 * density; p.strokeJoin = Paint.Join.ROUND
                p.color = 0xFF1F1710.toInt(); c.drawPath(tri, p)
                p.style = Paint.Style.FILL
                c.drawRect(m - 2.2f * density, m * 0.7f, m + 2.2f * density, m * 1.25f, p)
                c.drawCircle(m, m * 1.45f, 2.6f * density, p)
            }
            MapTheme.TACTICAL -> {
                // Reticle on the objective.
                p.style = Paint.Style.STROKE; p.color = 0xFF050A06.toInt(); p.strokeWidth = 5 * density
                c.drawCircle(m, m, m * 0.62f, p)
                p.color = 0xFFFFD23F.toInt(); p.strokeWidth = 2.4f * density
                c.drawCircle(m, m, m * 0.62f, p)
                for (a in 0 until 4) {
                    c.save(); c.rotate(a * 90f, m, m)
                    c.drawLine(m, m * 0.08f, m, m * 0.5f, p)
                    c.restore()
                }
                p.style = Paint.Style.FILL; c.drawCircle(m, m, 2.6f * density, p)
            }
            MapTheme.SPACE -> {
                // Ringed planet: the ring passes behind the top half and in front of the bottom half.
                val ring = android.graphics.RectF(m * 0.1f, m * 0.68f, m * 1.9f, m * 1.32f)
                val pr = m * 0.52f
                c.save(); c.rotate(-22f, m, m)
                p.style = Paint.Style.STROKE; p.strokeCap = Paint.Cap.ROUND
                fun half(start: Float) {
                    p.color = 0xFF04060C.toInt(); p.strokeWidth = 6 * density; c.drawArc(ring, start, 180f, false, p)
                    p.color = theme.accent; p.strokeWidth = 3 * density; c.drawArc(ring, start, 180f, false, p)
                }
                half(180f)
                p.style = Paint.Style.FILL
                p.color = 0xFF04060C.toInt(); c.drawCircle(m, m, pr + 2 * density, p)
                p.shader = android.graphics.RadialGradient(m * 0.8f, m * 0.72f, pr * 1.7f, 0xFFFFD39A.toInt(), 0xFFF07A1E.toInt(), android.graphics.Shader.TileMode.CLAMP)
                c.drawCircle(m, m, pr, p)
                p.shader = null; p.style = Paint.Style.STROKE
                half(0f)
                c.restore()
            }
            MapTheme.SAMURAI -> {
                // Red sun with a torii gate.
                p.color = 0xFFFBF6EA.toInt(); c.drawCircle(m, m, m * 0.92f, p)
                p.color = theme.accent; c.drawCircle(m, m, m * 0.8f, p)
                p.color = 0xFFFBF6EA.toInt()
                val roof = Path().apply {
                    moveTo(m * 0.42f, m * 0.58f); quadTo(m, m * 0.74f, m * 1.58f, m * 0.58f)
                    lineTo(m * 1.52f, m * 0.76f); quadTo(m, m * 0.88f, m * 0.48f, m * 0.76f); close()
                }
                c.drawPath(roof, p)
                c.drawRect(m * 0.6f, m * 0.98f, m * 1.4f, m * 1.08f, p)
                for (x in listOf(0.7f, 1.18f)) c.drawRect(m * x, m * 0.8f, m * (x + 0.12f), m * 1.5f, p)
            }
            MapTheme.NORDIC -> {
                val tri = Path().apply {
                    moveTo(m * 0.35f, m * 0.45f); lineTo(m * 1.65f, m * 0.45f); lineTo(m, m * 1.7f); close()
                }
                p.color = 0xFF2A2618.toInt(); p.style = Paint.Style.STROKE; p.strokeWidth = 5 * density
                p.strokeJoin = Paint.Join.MITER
                c.drawPath(tri, p)
                p.style = Paint.Style.FILL; p.color = theme.accent
                c.drawPath(tri, p)
            }
        }
        return bmp
    }

    /** Player arrow; shape varies a little per theme. */
    fun playerArrow(theme: MapTheme, density: Float): Bitmap {
        val s = (26 * density).toInt()
        val bmp = Bitmap.createBitmap(s, s, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        val notch = when (theme) {
            MapTheme.CITY -> 0.7f      // wide arrow
            MapTheme.FRONTIER -> 0.62f // slimmer arrowhead
            MapTheme.NORDIC -> 0.78f   // shallow chevron
            MapTheme.NEON -> 0.74f
            MapTheme.WASTELAND -> 0.66f
            MapTheme.TACTICAL -> 0.8f  // flat chevron
            MapTheme.SPACE -> 0.72f
            MapTheme.SAMURAI -> 0.64f  // arrowhead
        }
        val inset = if (theme == MapTheme.FRONTIER || theme == MapTheme.SPACE) 0.24f else 0.16f
        val path = Path().apply {
            moveTo(s / 2f, s * 0.06f)
            lineTo(s * (1 - inset), s * 0.9f)
            lineTo(s / 2f, s * notch)
            lineTo(s * inset, s * 0.9f)
            close()
        }
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.arrowFill })
        c.drawPath(path, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.arrowStroke; style = Paint.Style.STROKE; strokeWidth = 1.6f * density
            strokeJoin = Paint.Join.ROUND
        })
        return bmp
    }
}
