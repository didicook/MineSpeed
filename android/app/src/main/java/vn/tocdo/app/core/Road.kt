package vn.tocdo.app.core

import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.sqrt

/** One drivable OSM way, as stored in vn_speed.sqlite (schema v3). Coordinates are degrees * 1e6. */
class Road(
    val id: Long,
    val highway: String,
    /** 1 = only along node order, -1 = only against node order, 0 = both directions. */
    val oneway: Int,
    val limitFwd: Int,
    val limitBwd: Int,
    /** bit0 = limitFwd inferred, bit1 = limitBwd inferred. */
    val limitSrc: Int,
    val defUrban: Int,
    val defRural: Int,
    val name: String?,
    val lat: IntArray,
    val lon: IntArray,
) {
    val alwaysUrban: Boolean get() = highway in ALWAYS_URBAN

    fun inferred(forward: Boolean): Boolean = limitSrc and (if (forward) 1 else 2) != 0

    fun startsOrEndsAt(other: Road): Boolean {
        val n = lat.size - 1
        val m = other.lat.size - 1
        fun eq(i: Int, j: Int) = lat[i] == other.lat[j] && lon[i] == other.lon[j]
        return eq(0, 0) || eq(0, m) || eq(n, 0) || eq(n, m)
    }

    companion object {
        val ALWAYS_URBAN = setOf(
            "residential", "unclassified", "living_street", "motorway_link", "trunk_link",
            "primary_link", "secondary_link", "tertiary_link",
        )
    }
}

object Geo {
    const val CELL_DEG = 0.005
    const val M_PER_DEG_LAT = 110_540.0
    const val M_PER_DEG_LON_EQ = 111_320.0

    /** Same formula as build_speed_db.py: floor(lat/0.005)*100000 + floor(lon/0.005). */
    fun cellOf(lat: Double, lon: Double): Long =
        floor(lat / CELL_DEG).toLong() * 100_000L + floor(lon / CELL_DEG).toLong()

    fun neighbors(cell: Long): LongArray {
        val cy = Math.floorDiv(cell, 100_000L)
        val cx = Math.floorMod(cell, 100_000L)
        val out = LongArray(9)
        var k = 0
        for (dy in -1..1) for (dx in -1..1) out[k++] = (cy + dy) * 100_000L + (cx + dx)
        return out
    }

    /** Distance in metres between two points (equirectangular; accurate for the short hops we need). */
    fun distanceM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val x = (lon2 - lon1) * M_PER_DEG_LON_EQ * cos(Math.toRadians((lat1 + lat2) / 2))
        val y = (lat2 - lat1) * M_PER_DEG_LAT
        return sqrt(x * x + y * y)
    }

    /** Compass bearing in degrees [0, 360) of vector (dx east, dy north). */
    fun bearingDeg(dx: Double, dy: Double): Double {
        val b = Math.toDegrees(atan2(dx, dy))
        return if (b < 0) b + 360 else b
    }

    /** Smallest absolute difference between two bearings, in [0, 180]. */
    fun angleDiff(a: Double, b: Double): Double {
        val d = Math.floorMod(((a - b) * 1000).toLong(), 360_000L) / 1000.0
        return if (d > 180) 360 - d else d
    }
}

/** Decoder for the `geom` blob (meta geom_encoding = delta-varint-v1). */
object GeomCodec {
    fun decode(blob: ByteArray): Pair<IntArray, IntArray> {
        var lat = readInt32Le(blob, 0)
        var lon = readInt32Le(blob, 4)
        val lats = ArrayList<Int>(16).apply { add(lat) }
        val lons = ArrayList<Int>(16).apply { add(lon) }
        var pos = 8
        while (pos < blob.size) {
            var r = readVarint(blob, pos); pos = r.second; lat += zigzag(r.first)
            r = readVarint(blob, pos); pos = r.second; lon += zigzag(r.first)
            lats.add(lat); lons.add(lon)
        }
        return lats.toIntArray() to lons.toIntArray()
    }

    private fun readInt32Le(b: ByteArray, o: Int): Int =
        (b[o].toInt() and 0xFF) or ((b[o + 1].toInt() and 0xFF) shl 8) or
            ((b[o + 2].toInt() and 0xFF) shl 16) or ((b[o + 3].toInt() and 0xFF) shl 24)

    private fun readVarint(b: ByteArray, start: Int): Pair<Long, Int> {
        var result = 0L
        var shift = 0
        var pos = start
        while (true) {
            val v = b[pos++].toInt() and 0xFF
            result = result or ((v and 0x7F).toLong() shl shift)
            if (v and 0x80 == 0) break
            shift += 7
        }
        return result to pos
    }

    private fun zigzag(n: Long): Int = ((n ushr 1) xor -(n and 1)).toInt()
}
