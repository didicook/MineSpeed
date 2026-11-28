package vn.tocdo.app.core

import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sqrt

/** Where the roads come from: the SQLite file in the app, a fake in unit tests. */
interface RoadSource {
    /** All roads that touch any of the given grid cells. */
    fun roadsInCells(cells: LongArray): List<Road>

    /** True if the cell is a built-up area (cell_info.urban = 1). */
    fun isUrbanCell(cell: Long): Boolean
}

data class MatchResult(
    val road: Road,
    /** True if travelling along the way's node order. */
    val forward: Boolean,
    val distanceM: Double,
    val limit: Int,
    val inferred: Boolean,
)

/**
 * Snaps each GPS fix to one road, following the plan (section "Map matching"):
 * candidates from the 9 cells around the car, reject > 35 m, heading check above 10 km/h,
 * score = distance + 0.5 * angle - 10 (current road) - 5 (connected to current road),
 * and only switch road after 2 consecutive fixes choose the same new road.
 */
class RoadMatcher(private val source: RoadSource) {
    private var cachedCell = Long.MIN_VALUE
    private var candidates: List<Road> = emptyList()
    private var current: Road? = null
    private var currentForward = true
    private var pendingId: Long? = null
    private var misses = 0

    fun reset() {
        cachedCell = Long.MIN_VALUE
        candidates = emptyList()
        current = null
        pendingId = null
        misses = 0
    }

    private class Scored(val road: Road, val forward: Boolean, val distance: Double, val score: Double)

    /**
     * @param bearing GPS course over ground in degrees, or null if unknown.
     * @return the matched road with its limit for the travel direction, or null ("--").
     */
    fun match(lat: Double, lon: Double, speedKmh: Double, bearing: Double?): MatchResult? {
        val cell = Geo.cellOf(lat, lon)
        if (cell != cachedCell) {
            candidates = source.roadsInCells(Geo.neighbors(cell))
            cachedCell = cell
        }
        val heading = if (bearing != null && speedKmh >= HEADING_MIN_KMH) bearing else null
        val cur = current

        var best: Scored? = null
        var curScored: Scored? = null
        for (road in candidates) {
            val s = score(road, lat, lon, heading, cur) ?: continue
            if (road.id == cur?.id) curScored = s
            if (best == null || s.score < best.score) best = s
        }

        val chosen: Scored? = when {
            // Stopped / crawling: never change road.
            cur != null && speedKmh < HOLD_BELOW_KMH -> {
                misses = 0
                curScored ?: Scored(cur, currentForward, Double.NaN, 0.0)
            }
            best == null -> {
                misses++
                if (misses >= 2 || cur == null) null else Scored(cur, currentForward, Double.NaN, 0.0)
            }
            cur == null || best.road.id == cur.id -> {
                misses = 0; pendingId = null; best
            }
            pendingId == best.road.id -> {
                misses = 0; pendingId = null; best
            }
            else -> {
                misses = 0
                pendingId = best.road.id
                curScored ?: Scored(cur, currentForward, Double.NaN, 0.0)
            }
        }

        if (chosen == null) {
            current = null
            pendingId = null
            return null
        }
        current = chosen.road
        currentForward = chosen.forward
        val road = chosen.road
        val inferred = road.inferred(chosen.forward)
        val limit = if (!inferred) {
            if (chosen.forward) road.limitFwd else road.limitBwd
        } else if (road.alwaysUrban || source.isUrbanCell(cell)) {
            road.defUrban
        } else {
            road.defRural
        }
        return MatchResult(road, chosen.forward, chosen.distance, limit, inferred)
    }

    private fun score(road: Road, lat: Double, lon: Double, heading: Double?, cur: Road?): Scored? {
        // Equirectangular projection centred on the car; units are metres, car at (0, 0).
        val kx = cos(Math.toRadians(lat)) * Geo.M_PER_DEG_LON_EQ / 1e6
        val ky = Geo.M_PER_DEG_LAT / 1e6
        val lat0 = lat * 1e6
        val lon0 = lon * 1e6
        var bestD = Double.MAX_VALUE
        var segDx = 0.0
        var segDy = 0.0
        var ax = (road.lon[0] - lon0) * kx
        var ay = (road.lat[0] - lat0) * ky
        for (i in 1 until road.lat.size) {
            val bx = (road.lon[i] - lon0) * kx
            val by = (road.lat[i] - lat0) * ky
            val dx = bx - ax
            val dy = by - ay
            val len2 = dx * dx + dy * dy
            val t = if (len2 == 0.0) 0.0 else ((-ax * dx - ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx
            val py = ay + t * dy
            val d = sqrt(px * px + py * py)
            if (d < bestD && len2 > 0.0) {
                bestD = d; segDx = dx; segDy = dy
            }
            ax = bx; ay = by
        }
        if (bestD > MAX_DIST_M) return null

        val forward: Boolean
        var angle = 0.0
        if (heading != null) {
            val segBearing = Geo.bearingDeg(segDx, segDy)
            val dF = Geo.angleDiff(heading, segBearing)
            val dB = Geo.angleDiff(heading, segBearing + 180)
            when (road.oneway) {
                1 -> { if (dF > 90) return null; forward = true; angle = dF }
                -1 -> { if (dB > 90) return null; forward = false; angle = dB }
                else -> { forward = dF <= dB; angle = min(dF, dB) }
            }
        } else {
            forward = when (road.oneway) {
                1 -> true
                -1 -> false
                else -> if (road.id == cur?.id) currentForward else true
            }
        }

        var score = bestD + ANGLE_WEIGHT * angle
        if (cur != null) {
            if (road.id == cur.id) score -= CURRENT_BONUS
            else if (road.startsOrEndsAt(cur)) score -= CONNECTED_BONUS
        }
        return Scored(road, forward, bestD, score)
    }

    companion object {
        const val MAX_DIST_M = 35.0
        const val HEADING_MIN_KMH = 10.0
        const val HOLD_BELOW_KMH = 5.0
        const val ANGLE_WEIGHT = 0.5
        const val CURRENT_BONUS = 10.0
        const val CONNECTED_BONUS = 5.0
    }
}
