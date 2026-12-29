package dev.austin.gamemaps.offline

import kotlin.math.PI
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.tan

/** One square of the map. */
data class TileId(val z: Int, val x: Int, val y: Int)

/** A saved circle of map. Plain Kotlin so it's unit-tested. */
data class OfflineArea(
    val id: Long, val name: String, val lat: Double, val lon: Double, val radiusM: Double,
    val savedAt: Long = 0, val tiles: Int = 0, val bytes: Long = 0,
    /** Every square is there (false: stopped partway; Update finishes it). */
    val complete: Boolean = false,
) {
    /** The squares that cover it: zoomed-out ones first, then outward from the middle, so a partial save is still useful. */
    fun cover(): List<TileId> = (0..MAX_ZOOM).flatMap { z ->
        val n = 1 shl z
        val cx = (lon + 180) / 360 * n
        val cy = (1 - asinh(tan(Math.toRadians(lat))) / PI) / 2 * n
        val tileM = EARTH_M * cos(Math.toRadians(lat)) / n
        val r = radiusM / tileM
        val found = ArrayList<Pair<Double, TileId>>()
        for (x in floor(cx - r).toInt()..floor(cx + r).toInt()) for (y in floor(cy - r).toInt()..floor(cy + r).toInt()) {
            if (y !in 0 until n) continue
            // Distance from the middle to the nearest edge of this square.
            val d = hypot(maxOf(x - cx, 0.0, cx - x - 1), maxOf(y - cy, 0.0, cy - y - 1))
            if (d <= r) found += d to TileId(z, Math.floorMod(x, n), y)
        }
        found.distinctBy { it.second }.sortedBy { it.first }.map { it.second }
    }

    companion object {
        /** The map data's most detailed level; closer zooms are drawn from it. */
        const val MAX_ZOOM = 14
        private const val EARTH_M = 40_075_016.7

        // OpenFreeMap's terms for offline downloads: each one at most 3,000 squares and 50 MB, 4 requests at a time.
        const val MAX_TILES = 3_000
        const val MAX_BYTES = 50_000_000L
        const val PARALLEL = 4

        val SIZES_MI = listOf(5, 10, 20)
    }
}

/** What a map request is asking for. */
sealed interface MapRequest {
    data class Tile(val id: TileId) : MapRequest
    /** The list of where the squares are, or letter shapes for the street names. */
    data class File(val key: String, val savedFirst: Boolean) : MapRequest

    companion object {
        const val HOST = "tiles.openfreemap.org"
        // The part after /planet/ is the week's version: a saved square answers for every version.
        private val TILE = Regex("""^/planet/[^/]+/(\d+)/(\d+)/(\d+)\.pbf$""")

        fun of(host: String, path: String): MapRequest? {
            if (host != HOST) return null
            TILE.find(path)?.let { m -> val (z, x, y) = m.destructured; return Tile(TileId(z.toInt(), x.toInt(), y.toInt())) }
            return when {
                path == "/planet" -> File(path, savedFirst = false)
                path.startsWith("/fonts/") -> File(path, savedFirst = true)
                else -> null
            }
        }
    }
}
