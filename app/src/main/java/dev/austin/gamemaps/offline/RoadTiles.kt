package dev.austin.gamemaps.offline

import java.io.ByteArrayInputStream
import java.util.zip.GZIPInputStream
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.sinh

/** One piece of road from a map square, cut off at the square's edge. */
class RoadLine(
    val lat: DoubleArray, val lon: DoubleArray,
    /** motorway, trunk, primary, secondary, tertiary, minor or service. */
    val cls: String,
    val ramp: Boolean, val toll: Boolean,
    /** 1 = one way along the line, -1 = against it, 0 = both ways. */
    val oneway: Int,
    /** 0 on the ground, above it on bridges, below it in tunnels. */
    val level: Int,
    /** Parking aisles and driveways: only for getting in and out. */
    val lot: Boolean = false,
    /** Gated or private: only when there's no other way (you may live there). */
    val gated: Boolean = false,
)

/** Where a street's name is written. */
class NameLine(val lat: DoubleArray, val lon: DoubleArray, val name: String)

class RoadTile(val roads: List<RoadLine>, val names: List<NameLine>)

/**
 * Reads the streets out of a saved map square (Mapbox Vector Tile, OpenMapTiles layers).
 * Plain Kotlin so it's unit-tested.
 */
object RoadTiles {
    private val DRIVABLE = setOf("motorway", "trunk", "primary", "secondary", "tertiary", "minor", "service")

    fun read(id: TileId, body: ByteArray): RoadTile {
        if (body.isEmpty()) return RoadTile(emptyList(), emptyList())
        val roads = ArrayList<RoadLine>(); val names = ArrayList<NameLine>()
        val pb = Pb(unzip(body))
        while (pb.next()) if (pb.field == 3) layer(pb.sub(), id, roads, names) else pb.skip()
        return RoadTile(roads, names)
    }

    private fun unzip(b: ByteArray) =
        if (b.size > 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()) GZIPInputStream(ByteArrayInputStream(b)).use { it.readBytes() } else b

    private fun layer(pb: Pb, id: TileId, roads: MutableList<RoadLine>, names: MutableList<NameLine>) {
        var name = ""; var extent = 4096
        val keys = ArrayList<String>(); val values = ArrayList<Any?>(); val features = ArrayList<Pb>()
        while (pb.next()) when (pb.field) {
            1 -> { name = pb.string(); if (name != "transportation" && name != "transportation_name") return }
            2 -> features += pb.sub()
            3 -> keys += pb.string()
            4 -> values += value(pb.sub())
            5 -> extent = pb.varint().toInt()
            else -> pb.skip()
        }
        for (f in features) {
            var type = 0; var tags: Pb? = null; var geom: Pb? = null
            while (f.next()) when (f.field) {
                2 -> tags = f.sub(); 3 -> type = f.varint().toInt(); 4 -> geom = f.sub(); else -> f.skip()
            }
            if (type != 2 || geom == null) continue // lines only
            val p = HashMap<String, Any?>()
            tags?.let { t -> while (!t.done) { val k = t.varint().toInt(); if (t.done) break; val v = t.varint().toInt(); p[keys[k]] = values[v] } }
            if (name == "transportation") {
                val cls = p["class"] as? String ?: continue
                if (cls !in DRIVABLE) continue
                val service = p["service"] as? String
                for (line in lines(geom)) for (part in clip(line, extent)) roads += RoadLine(
                    lats(part, id, extent), lons(part, id, extent), cls,
                    ramp = int(p["ramp"]) == 1, toll = int(p["toll"]) == 1, oneway = int(p["oneway"]),
                    level = when (p["brunnel"]) {
                        "bridge" -> int(p["layer"]).coerceAtLeast(1)
                        "tunnel" -> int(p["layer"]).coerceAtMost(-1)
                        else -> 0
                    },
                    lot = service == "parking_aisle" || service == "driveway" || service == "drive-through",
                    gated = p["access"] == "no",
                )
            } else {
                val label = (p["name:latin"] ?: p["name"]) as? String ?: road(p["ref"] as? String, p["network"] as? String) ?: continue
                for (line in lines(geom)) if (line.size >= 4) names += NameLine(lats(line, id, extent), lons(line, id, extent), label)
            }
        }
    }

    /** "35E" on the interstate network -> "I-35E". */
    private fun road(ref: String?, network: String?): String? = when {
        ref.isNullOrBlank() -> null
        network == "us-interstate" -> "I-$ref"
        network == "us-highway" -> "US $ref"
        network == "us-state" -> "Highway $ref"
        else -> ref
    }

    private fun int(v: Any?): Int = when (v) { is Number -> v.toInt(); is Boolean -> if (v) 1 else 0; else -> 0 }

    private fun value(pb: Pb): Any? {
        var v: Any? = null
        while (pb.next()) v = when (pb.field) {
            1 -> pb.string()
            2 -> Float.fromBits(pb.fixed32())
            3 -> Double.fromBits(pb.fixed64())
            6 -> pb.varint().let { (it ushr 1) xor -(it and 1) }
            7 -> pb.varint() != 0L
            else -> pb.varint()
        }
        return v
    }

    /** Lines as x0,y0,x1,y1… in the square's own units. */
    private fun lines(g: Pb): List<IntArray> {
        val out = ArrayList<IntArray>(); var cur = IntList()
        var x = 0; var y = 0
        fun zig(): Int { val v = g.varint(); return ((v ushr 1) xor -(v and 1)).toInt() }
        while (!g.done) {
            val c = g.varint().toInt()
            repeat(c ushr 3) {
                when (c and 7) {
                    1 -> { if (cur.size >= 4) out += cur.toArray(); cur = IntList(); x += zig(); y += zig(); cur.add(x); cur.add(y) }
                    2 -> { x += zig(); y += zig(); cur.add(x); cur.add(y) }
                }
            }
        }
        if (cur.size >= 4) out += cur.toArray()
        return out
    }

    /** Squares overlap a little: keep only what's inside, so neighbors meet exactly at the edge. */
    private fun clip(l: IntArray, extent: Int): List<DoubleArray> {
        val e = extent.toDouble()
        val out = ArrayList<DoubleArray>(); var cur = ArrayList<Double>()
        fun flush() { if (cur.size >= 4) out += cur.toDoubleArray(); cur = ArrayList() }
        for (i in 0 until l.size / 2 - 1) {
            val ax = l[2 * i].toDouble(); val ay = l[2 * i + 1].toDouble()
            val dx = l[2 * i + 2] - ax; val dy = l[2 * i + 3] - ay
            if (dx == 0.0 && dy == 0.0) continue
            var t0 = 0.0; var t1 = 1.0; var inside = true
            for ((d, q) in arrayOf(-dx to ax, dx to e - ax, -dy to ay, dy to e - ay)) {
                if (d == 0.0) { if (q < 0) inside = false }
                else { val r = q / d; if (d < 0) t0 = maxOf(t0, r) else t1 = minOf(t1, r) }
            }
            if (!inside || t0 >= t1) { flush(); continue }
            if (t0 > 0 || cur.isEmpty()) { flush(); cur.add(ax + t0 * dx); cur.add(ay + t0 * dy) }
            cur.add(ax + t1 * dx); cur.add(ay + t1 * dy)
            if (t1 < 1) flush()
        }
        flush()
        return out
    }

    private fun lons(p: DoubleArray, id: TileId, extent: Int) =
        DoubleArray(p.size / 2) { (id.x + p[2 * it] / extent) / (1 shl id.z) * 360 - 180 }
    private fun lats(p: DoubleArray, id: TileId, extent: Int) =
        DoubleArray(p.size / 2) { Math.toDegrees(atan(sinh(PI * (1 - 2 * (id.y + p[2 * it + 1] / extent) / (1 shl id.z))))) }
    private fun lons(p: IntArray, id: TileId, extent: Int) = lons(DoubleArray(p.size) { p[it].toDouble() }, id, extent)
    private fun lats(p: IntArray, id: TileId, extent: Int) = lats(DoubleArray(p.size) { p[it].toDouble() }, id, extent)

    private class IntList { private var a = IntArray(32); var size = 0; private set
        fun add(v: Int) { if (size == a.size) a = a.copyOf(size * 2); a[size++] = v }
        fun toArray() = a.copyOf(size) }

    /** Just enough protocol-buffer reading for map squares. */
    private class Pb(private val b: ByteArray, private var i: Int = 0, private val end: Int = b.size) {
        var field = 0; private set
        private var wire = 0
        val done get() = i >= end
        fun next(): Boolean { if (done) return false; val k = varint().toInt(); field = k ushr 3; wire = k and 7; return true }
        fun varint(): Long {
            var r = 0L; var s = 0
            while (true) { val c = b[i++].toInt(); r = r or ((c and 127).toLong() shl s); if (c >= 0) return r; s += 7 }
        }
        fun sub(): Pb { val n = varint().toInt(); val p = Pb(b, i, i + n); i += n; return p }
        fun string(): String { val n = varint().toInt(); val s = String(b, i, n, Charsets.UTF_8); i += n; return s }
        fun fixed32(): Int { var v = 0; for (k in 0..3) v = v or ((b[i++].toInt() and 255) shl (8 * k)); return v }
        fun fixed64(): Long { var v = 0L; for (k in 0..7) v = v or ((b[i++].toLong() and 255) shl (8 * k)); return v }
        fun skip() { when (wire) { 0 -> varint(); 1 -> i += 8; 2 -> { val n = varint().toInt(); i += n }; 5 -> i += 4 } }
    }
}
