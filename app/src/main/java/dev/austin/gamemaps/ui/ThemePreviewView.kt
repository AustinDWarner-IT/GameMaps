package dev.austin.gamemaps.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.view.View
import dev.austin.gamemaps.map.MapTheme
import dev.austin.gamemaps.map.ThemeArt
import dev.austin.gamemaps.map.ThemePalette

/**
 * A little painted map in a theme's colors: park, river, streets, a freeway, the route,
 * the player arrow, a place icon and the destination marker. Used by the theme picker.
 */
class ThemePreviewView(ctx: Context, private val theme: MapTheme) : View(ctx) {
    private val d = resources.displayMetrics.density
    private val pal = ThemePalette.of(ctx, theme)
    private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND; strokeJoin = Paint.Join.ROUND }
    private val arrow: Bitmap = ThemeArt.playerArrow(theme, d * 0.9f)
    private val dest: Bitmap = ThemeArt.destination(theme, d * 0.55f)
    private val poi: Bitmap? = ThemeArt.poiIcons(theme, d * 0.8f)["poi-food"]
    var picked = false
        set(v) { field = v; invalidate() }

    override fun onDraw(c: Canvas) {
        val w = width.toFloat(); val h = height.toFloat()
        val r = (theme.hud.radiusDp + 8f) * d
        val clip = Path().apply { addRoundRect(RectF(0f, 0f, w, h), r, r, Path.Direction.CW) }
        c.save(); c.clipPath(clip)
        c.drawColor(pal.bg or 0xFF000000.toInt())
        p.style = Paint.Style.FILL
        p.color = pal.park or 0xFF000000.toInt(); c.drawCircle(w * 0.18f, h * 0.22f, w * 0.22f, p)
        // River
        p.style = Paint.Style.STROKE; p.color = pal.water or 0xFF000000.toInt(); p.strokeWidth = 14 * d
        c.drawPath(Path().apply { moveTo(-10f, h * 0.78f); cubicTo(w * 0.3f, h * 0.62f, w * 0.6f, h * 0.98f, w + 10f, h * 0.82f) }, p)
        // Blocks
        p.style = Paint.Style.FILL; p.color = pal.building or 0xFF000000.toInt()
        for ((x, y) in listOf(0.55f to 0.12f, 0.72f to 0.12f, 0.55f to 0.36f, 0.08f to 0.5f)) c.drawRect(w * x, h * y, w * x + w * 0.13f, h * y + h * 0.14f, p)
        // Streets, avenue, freeway
        p.style = Paint.Style.STROKE
        p.color = pal.minor or 0xFF000000.toInt(); p.strokeWidth = 2.2f * d
        for (x in listOf(0.3f, 0.7f)) c.drawLine(w * x, 0f, w * x, h, p)
        c.drawLine(0f, h * 0.32f, w, h * 0.32f, p)
        p.color = pal.major or 0xFF000000.toInt(); p.strokeWidth = 3.5f * d
        c.drawLine(0f, h * 0.55f, w, h * 0.5f, p)
        p.color = pal.motorway or 0xFF000000.toInt(); p.strokeWidth = 5f * d
        c.drawLine(w * 0.88f, 0f, w * 0.78f, h, p)
        // Route from the arrow to the destination
        val route = Path().apply { moveTo(w * 0.3f, h * 0.9f); lineTo(w * 0.3f, h * 0.53f); lineTo(w * 0.7f, h * 0.51f); lineTo(w * 0.7f, h * 0.2f) }
        p.color = android.graphics.Color.parseColor(theme.routeCasing); p.strokeWidth = 7 * d; c.drawPath(route, p)
        p.color = android.graphics.Color.parseColor(theme.routeColor); p.strokeWidth = 4 * d; c.drawPath(route, p)
        poi?.let { c.drawBitmap(it, w * 0.42f, h * 0.2f, null) }
        c.drawBitmap(dest, w * 0.7f - dest.width / 2f, h * 0.2f - dest.height / 2f, null)
        c.drawBitmap(arrow, w * 0.3f - arrow.width / 2f, h * 0.82f - arrow.height / 2f, null)
        // Name strip
        p.style = Paint.Style.FILL
        p.color = theme.hud.card
        c.drawRect(0f, h - 30 * d, w, h, p)
        p.color = theme.hud.text; p.textSize = 13 * d
        p.typeface = Typeface.create(if (theme.hud.serif) Typeface.SERIF else Typeface.SANS_SERIF, Typeface.BOLD)
        p.letterSpacing = theme.hud.letterSpacing
        p.textAlign = Paint.Align.CENTER
        c.drawText(theme.label.substringBefore(" (").uppercase(), w / 2, h - 10 * d, p)
        c.restore()
        // Selection ring
        p.style = Paint.Style.STROKE
        p.color = if (picked) theme.accent else withAlpha(theme.hud.text, 0x30)
        p.strokeWidth = (if (picked) 3f else 1f) * d
        val inset = p.strokeWidth / 2
        c.drawRoundRect(RectF(inset, inset, w - inset, h - inset), r, r, p)
    }
}
