package dev.austin.gamemaps.offline

import dev.austin.gamemaps.nav.SearchClient
import org.maplibre.geojson.Point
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

/** The streets to have on hand while driving a route, in case the signal drops. Plain Kotlin so it's unit-tested. */
object RouteCorridor {
    /** Everything this close to the route, and further out around each turn, where a missed one takes you. */
    private const val ALONG_M = 800.0
    private const val TURN_M = 2_500.0
    const val MAX_TILES = 600

    /** Most detailed squares along [points] between [fromM] and [toM] meters, in driving order. */
    fun cover(points: List<Point>, cumulativeM: DoubleArray, turns: List<Point>, fromM: Double, toM: Double): List<TileId> {
        if (points.isEmpty()) return emptyList()
        val out = LinkedHashSet<TileId>()
        val around = turns.map { t -> val i = points.indices.minBy { SearchClient.distance(points[it], t) }; cumulativeM[i] to points[i] }
        var next = fromM
        for (i in points.indices) {
            val last = i == points.lastIndex
            // Long straights have few points: step along them.
            while (next <= cumulativeM[i] || (last && out.isEmpty())) {
                if (next > toM && out.isNotEmpty()) return out.take(MAX_TILES)
                val a = points[(i - 1).coerceAtLeast(0)]; val b = points[i]
                val len = cumulativeM[i] - cumulativeM[(i - 1).coerceAtLeast(0)]
                val t = if (len <= 0) 1.0 else (1 - (cumulativeM[i] - next) / len).coerceIn(0.0, 1.0)
                squares(a.latitude() + t * (b.latitude() - a.latitude()), a.longitude() + t * (b.longitude() - a.longitude()), ALONG_M, out)
                for ((m, p) in around) if (m >= next && m < next + STEP_M) squares(p.latitude(), p.longitude(), TURN_M, out)
                next += STEP_M
            }
        }
        return out.take(MAX_TILES)
    }
    private const val STEP_M = 500.0

    /** Squares that touch a box reaching [r] meters each way. */
    private fun squares(lat: Double, lon: Double, r: Double, into: MutableSet<TileId>) {
        val n = 1 shl OfflineArea.MAX_ZOOM
        val dLon = r / (111_320.0 * cos(Math.toRadians(lat))); val dLat = r / 110_540.0
        fun x(l: Double) = floor((l + 180) / 360 * n).toInt()
        fun y(l: Double) = floor((1 - asinh(tan(Math.toRadians(l))) / PI) / 2 * n).toInt()
        for (x in x(lon - dLon)..x(lon + dLon)) for (y in y(lat + dLat)..y(lat - dLat)) into += TileId(OfflineArea.MAX_ZOOM, Math.floorMod(x, n), y)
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
