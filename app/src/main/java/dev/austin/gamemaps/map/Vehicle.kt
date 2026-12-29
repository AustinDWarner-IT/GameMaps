package dev.austin.gamemaps.map

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BlurMaskFilter
import androidx.core.content.ContextCompat
import dev.austin.gamemaps.R
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import dev.austin.gamemaps.settings.Settings

/**
 * The player marker you drive around as. Drawn top-down in code, nose up, in the current
 * theme's arrow colors so it fits every map style.
 */
enum class Vehicle(val label: String) {
    ARROW("Arrow"),
    BLACKOUT_TRUCK("Blacked-out pickup"),
    TRUCK("Pickup truck"),
    SEDAN("Sedan"),
    SUV("SUV"),
    SPORTS("Sports car"),
    MOTORCYCLE("Motorcycle");

    companion object {
        val current: Vehicle get() = entries.firstOrNull { it.name == Settings.vehicle.value } ?: ARROW
    }
}

object VehicleArt {
    /** Marker bitmap for [v] in [theme], nose pointing up. */
    fun bitmap(ctx: Context, v: Vehicle, theme: MapTheme, density: Float): Bitmap {
        if (v == Vehicle.ARROW) return ThemeArt.playerArrow(theme, density)
        if (v == Vehicle.BLACKOUT_TRUCK) return blackoutTruck(ctx, theme, density)
        // Width x length in dp.
        val (wDp, hDp) = when (v) {
            Vehicle.TRUCK -> 19f to 40f
            Vehicle.SUV -> 18f to 34f
            Vehicle.SEDAN -> 16f to 32f
            Vehicle.SPORTS -> 16f to 30f
            Vehicle.MOTORCYCLE -> 9f to 24f
            Vehicle.ARROW, Vehicle.BLACKOUT_TRUCK -> 26f to 26f
        }
        val pad = 3 * density
        val w = wDp * density; val h = hDp * density
        val bmp = Bitmap.createBitmap((w + 2 * pad).toInt(), (h + 2 * pad).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(pad, pad)
        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.arrowFill }
        val stroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.arrowStroke; style = Paint.Style.STROKE; strokeWidth = 1.6f * density; strokeJoin = Paint.Join.ROUND
        }
        val glass = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = theme.arrowStroke; alpha = 200 }
        val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33000000 }
        // Soft drop shadow so it reads on any map.
        c.drawRoundRect(RectF(1.5f * density, 2.5f * density, w + 1.5f * density, h + 2.5f * density), w * 0.3f, w * 0.3f, shade)

        fun body(r: RectF, rx: Float) { c.drawRoundRect(r, rx, rx, fill); c.drawRoundRect(r, rx, rx, stroke) }
        when (v) {
            Vehicle.TRUCK -> {
                body(RectF(0f, 0f, w, h), w * 0.22f)
                // Windshield, cab roof, rear window, then the open bed.
                c.drawRoundRect(RectF(w * 0.14f, h * 0.17f, w * 0.86f, h * 0.27f), 3 * density, 3 * density, glass)
                c.drawRoundRect(RectF(w * 0.16f, h * 0.40f, w * 0.84f, h * 0.46f), 2 * density, 2 * density, glass)
                c.drawRoundRect(RectF(w * 0.14f, h * 0.52f, w * 0.86f, h * 0.94f), 3 * density, 3 * density, stroke)
                c.drawLine(w * 0.14f, h * 0.73f, w * 0.86f, h * 0.73f, stroke)
            }
            Vehicle.SUV -> {
                body(RectF(0f, 0f, w, h), w * 0.24f)
                c.drawRoundRect(RectF(w * 0.14f, h * 0.18f, w * 0.86f, h * 0.31f), 3 * density, 3 * density, glass)
                c.drawRoundRect(RectF(w * 0.16f, h * 0.80f, w * 0.84f, h * 0.88f), 2 * density, 2 * density, glass)
                c.drawLine(w * 0.2f, h * 0.38f, w * 0.2f, h * 0.74f, stroke)
                c.drawLine(w * 0.8f, h * 0.38f, w * 0.8f, h * 0.74f, stroke)
            }
            Vehicle.SEDAN -> {
                body(RectF(0f, 0f, w, h), w * 0.34f)
                c.drawRoundRect(RectF(w * 0.14f, h * 0.24f, w * 0.86f, h * 0.38f), 3 * density, 3 * density, glass)
                c.drawRoundRect(RectF(w * 0.16f, h * 0.68f, w * 0.84f, h * 0.78f), 3 * density, 3 * density, glass)
            }
            Vehicle.SPORTS -> {
                val p = Path().apply {
                    moveTo(w * 0.5f, 0f)
                    cubicTo(w * 0.95f, h * 0.02f, w, h * 0.2f, w, h * 0.4f)
                    lineTo(w * 0.94f, h * 0.95f); quadTo(w * 0.5f, h * 1.02f, w * 0.06f, h * 0.95f)
                    lineTo(0f, h * 0.4f); cubicTo(0f, h * 0.2f, w * 0.05f, h * 0.02f, w * 0.5f, 0f); close()
                }
                c.drawPath(p, fill); c.drawPath(p, stroke)
                c.drawRoundRect(RectF(w * 0.18f, h * 0.34f, w * 0.82f, h * 0.56f), 4 * density, 4 * density, glass)
                c.drawLine(w * 0.1f, h * 0.9f, w * 0.9f, h * 0.9f, stroke)
            }
            Vehicle.MOTORCYCLE -> {
                c.drawRoundRect(RectF(w * 0.3f, 0f, w * 0.7f, h * 0.22f), w * 0.2f, w * 0.2f, glass)
                c.drawRoundRect(RectF(w * 0.3f, h * 0.78f, w * 0.7f, h), w * 0.2f, w * 0.2f, glass)
                body(RectF(w * 0.1f, h * 0.2f, w * 0.9f, h * 0.8f), w * 0.4f)
                c.drawLine(-w * 0.3f, h * 0.26f, w * 1.3f, h * 0.26f, stroke) // handlebars
            }
            Vehicle.ARROW, Vehicle.BLACKOUT_TRUCK -> Unit
        }
        return bmp
    }

    /**
     * Detailed gloss-black crew-cab pickup (res/drawable/vehicle_blackout_truck.xml): LED C-shaped
     * headlights, tinted glass, ribbed bed, wraparound taillights. A soft glow in the theme's arrow
     * color goes around it so a black truck still stands out on dark maps.
     */
    private fun blackoutTruck(ctx: Context, theme: MapTheme, density: Float): Bitmap {
        val art = ContextCompat.getDrawable(ctx, R.drawable.vehicle_blackout_truck)!!
        val w = 22f * density; val h = w * 240f / 100f
        val pad = 6f * density
        val bmp = Bitmap.createBitmap((w + 2 * pad).toInt(), (h + 2 * pad).toInt(), Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.translate(pad, pad)
        val body = RectF(w * 0.08f, h * 0.012f, w * 0.92f, h * 0.988f)
        val r = w * 0.12f
        // Drop shadow, then the theme-colored glow outline.
        c.drawRoundRect(RectF(body).apply { offset(1.2f * density, 2.4f * density) }, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = 0x66000000; maskFilter = BlurMaskFilter(3f * density, BlurMaskFilter.Blur.NORMAL)
        })
        c.drawRoundRect(body, r, r, Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = theme.arrowFill; alpha = 150; style = Paint.Style.STROKE; strokeWidth = 2.2f * density
            maskFilter = BlurMaskFilter(2.2f * density, BlurMaskFilter.Blur.NORMAL)
        })
        art.setBounds(0, 0, w.toInt(), h.toInt())
        art.draw(c)
        return bmp
    }
}
