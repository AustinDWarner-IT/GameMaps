package dev.austin.gamemaps.map

import android.content.Context
import android.graphics.Color
import org.json.JSONObject

/** Map colors read from a theme's style JSON, for previews drawn outside the map (Options, debug sheet). */
data class Palette(
    val bg: Int, val park: Int, val water: Int, val building: Int,
    val minor: Int, val major: Int, val motorway: Int, val label: Int,
)

object ThemePalette {
    private val cache = HashMap<MapTheme, Palette>()

    fun of(ctx: Context, theme: MapTheme): Palette = cache.getOrPut(theme) {
        val layers = JSONObject(ctx.assets.open(theme.asset).bufferedReader().use { it.readText() })
            .getJSONArray("layers")
        val byId = (0 until layers.length()).associate { layers.getJSONObject(it).let { l -> l.getString("id") to l } }
        fun color(id: String, key: String, fallback: Int): Int =
            runCatching { parse(byId.getValue(id).getJSONObject("paint").getString(key)) }.getOrDefault(fallback)
        Palette(
            bg = color("background", "background-color", Color.DKGRAY),
            park = color("park", "fill-color", Color.GRAY),
            water = color("water", "fill-color", Color.BLUE),
            building = color("building", "fill-color", Color.GRAY),
            minor = color("road-minor", "line-color", Color.LTGRAY),
            major = color("road-major", "line-color", Color.WHITE),
            motorway = color("road-motorway", "line-color", Color.WHITE),
            label = color("road-label", "text-color", Color.WHITE),
        )
    }

    /** "#rrggbb" or "rgba(r,g,b,a)". */
    private fun parse(s: String): Int {
        if (s.startsWith("rgba")) {
            val v = s.substringAfter('(').substringBefore(')').split(',').map { it.trim() }
            return Color.argb((v[3].toFloat() * 255).toInt(), v[0].toInt(), v[1].toInt(), v[2].toInt())
        }
        return Color.parseColor(s)
    }
}
