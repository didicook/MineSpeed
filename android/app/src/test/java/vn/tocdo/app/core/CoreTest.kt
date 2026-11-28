package vn.tocdo.app.core

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

private const val LAT0 = 21.0
private const val LON0 = 105.8

/** Point offset from (LAT0, LON0) by metres east / north. */
private fun pt(eastM: Double, northM: Double): Pair<Double, Double> =
    LAT0 + northM / Geo.M_PER_DEG_LAT to
        LON0 + eastM / (Geo.M_PER_DEG_LON_EQ * cos(Math.toRadians(LAT0)))

private fun road(
    id: Long, vararg pts: Pair<Double, Double>, oneway: Int = 0, hw: String = "primary",
    fwd: Int = 60, bwd: Int = 60, src: Int = 0, defUrban: Int = 50, defRural: Int = 80,
) = Road(
    id, hw, oneway, fwd, bwd, src, defUrban, defRural, "road$id",
    pts.map { Math.round(it.first * 1e6).toInt() }.toIntArray(),
    pts.map { Math.round(it.second * 1e6).toInt() }.toIntArray(),
)

private class FakeSource(val roads: List<Road>, val urban: Boolean = false) : RoadSource {
    override fun roadsInCells(cells: LongArray) = roads
    override fun isUrbanCell(cell: Long) = urban
}

class GeomCodecTest {
    @Test
    fun decodesBlobWrittenByPythonEncoder() {
        // build_speed_db.encode_geom([(21.028511,105.804817),(21.028611,105.804717),(20.5,106.25)])
        val hex = "9fde400111744e06c801c701c5c340c6ad36"
        val blob = hex.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
        val (lat, lon) = GeomCodec.decode(blob)
        assertArrayEquals(intArrayOf(21028511, 21028611, 20500000), lat)
        assertArrayEquals(intArrayOf(105804817, 105804717, 106250000), lon)
    }

    @Test
    fun cellMatchesPythonFormula() {
        // math.floor(21.0285/0.005)*100000 + math.floor(105.8048/0.005)
        assertEquals(420500000L + 21160L, Geo.cellOf(21.0285, 105.8048))
        val n = Geo.neighbors(Geo.cellOf(21.0285, 105.8048))
        assertEquals(9, n.size)
        assertTrue(n.contains(420400000L + 21159L))
        assertTrue(n.contains(420600000L + 21161L))
    }

    @Test
    fun angleDiffWraps() {
        assertEquals(20.0, Geo.angleDiff(350.0, 10.0), 1e-6)
        assertEquals(180.0, Geo.angleDiff(0.0, 180.0), 1e-6)
        assertEquals(90.0, Geo.bearingDeg(1.0, 0.0), 1e-6)
    }
}

class RoadMatcherTest {
    // Two east-west roads: A along y = 0, B parallel 25 m north.
    private val a = road(1, pt(-500.0, 0.0), pt(500.0, 0.0), fwd = 60)
    private val b = road(2, pt(-500.0, 25.0), pt(500.0, 25.0), fwd = 80, bwd = 80)

    @Test
    fun picksNearestRoad() {
        val m = RoadMatcher(FakeSource(listOf(a, b)))
        val (lat, lon) = pt(0.0, 3.0)
        val r = m.match(lat, lon, 40.0, 90.0)!!
        assertEquals(1L, r.road.id)
        assertEquals(60, r.limit)
        assertTrue(r.forward)
        assertEquals(3.0, r.distanceM, 0.3)
    }

    @Test
    fun noRoadWithin35mGivesNull() {
        val m = RoadMatcher(FakeSource(listOf(a)))
        val (lat, lon) = pt(0.0, -60.0)
        assertNull(m.match(lat, lon, 40.0, 90.0))
    }

    @Test
    fun oneWayAgainstTrafficIsRejected() {
        val oneWayEast = road(3, pt(-500.0, 0.0), pt(500.0, 0.0), oneway = 1, fwd = 90)
        val twoWay = road(4, pt(-500.0, 20.0), pt(500.0, 20.0), fwd = 50, bwd = 50)
        val m = RoadMatcher(FakeSource(listOf(oneWayEast, twoWay)))
        val (lat, lon) = pt(0.0, 2.0)
        // Driving west (270°) on the one-way-east road is impossible -> must pick the two-way road.
        assertEquals(4L, m.match(lat, lon, 50.0, 270.0)!!.road.id)
    }

    @Test
    fun backwardDirectionUsesLimitBwd() {
        val r = road(5, pt(-500.0, 0.0), pt(500.0, 0.0), fwd = 60, bwd = 40)
        val m = RoadMatcher(FakeSource(listOf(r)))
        val (lat, lon) = pt(0.0, 1.0)
        val res = m.match(lat, lon, 30.0, 270.0)!!
        assertFalse(res.forward)
        assertEquals(40, res.limit)
    }

    @Test
    fun switchingRoadNeedsTwoConsecutiveFixes() {
        val m = RoadMatcher(FakeSource(listOf(a, b)))
        var p = pt(0.0, 2.0)
        assertEquals(1L, m.match(p.first, p.second, 50.0, 90.0)!!.road.id)
        // Car now right on B: first fix still reports A, second one switches.
        p = pt(20.0, 25.0)
        assertEquals(1L, m.match(p.first, p.second, 50.0, 90.0)!!.road.id)
        p = pt(40.0, 25.0)
        assertEquals(2L, m.match(p.first, p.second, 50.0, 90.0)!!.road.id)
    }

    @Test
    fun singleGlitchDoesNotSwitch() {
        val m = RoadMatcher(FakeSource(listOf(a, b)))
        var p = pt(0.0, 2.0)
        m.match(p.first, p.second, 50.0, 90.0)
        p = pt(20.0, 25.0)                         // one bad fix near B
        assertEquals(1L, m.match(p.first, p.second, 50.0, 90.0)!!.road.id)
        p = pt(40.0, 1.0)                          // back on A
        assertEquals(1L, m.match(p.first, p.second, 50.0, 90.0)!!.road.id)
        p = pt(60.0, 25.0)                         // B again, but not consecutive with the first
        assertEquals(1L, m.match(p.first, p.second, 50.0, 90.0)!!.road.id)
    }

    @Test
    fun holdsRoadWhenStopped() {
        val m = RoadMatcher(FakeSource(listOf(a, b)))
        var p = pt(0.0, 2.0)
        m.match(p.first, p.second, 50.0, 90.0)
        p = pt(0.0, 25.0)
        assertEquals(1L, m.match(p.first, p.second, 2.0, null)!!.road.id)
        assertEquals(1L, m.match(p.first, p.second, 2.0, null)!!.road.id)
    }

    @Test
    fun inferredLimitDependsOnUrbanCell() {
        val r = road(6, pt(-500.0, 0.0), pt(500.0, 0.0), fwd = 80, bwd = 80, src = 3, defUrban = 50, defRural = 80)
        val (lat, lon) = pt(0.0, 1.0)
        val rural = RoadMatcher(FakeSource(listOf(r), urban = false)).match(lat, lon, 40.0, 90.0)!!
        assertTrue(rural.inferred)
        assertEquals(80, rural.limit)
        val urban = RoadMatcher(FakeSource(listOf(r), urban = true)).match(lat, lon, 40.0, 90.0)!!
        assertEquals(50, urban.limit)
    }

    @Test
    fun lostRoadAfterTwoMisses() {
        val m = RoadMatcher(FakeSource(listOf(a)))
        var p = pt(0.0, 1.0)
        m.match(p.first, p.second, 50.0, 90.0)
        p = pt(0.0, 100.0)
        assertEquals(1L, m.match(p.first, p.second, 50.0, 90.0)?.road?.id)
        assertNull(m.match(p.first, p.second, 50.0, 90.0))
    }
}

class SpeedLogicTest {
    @Test
    fun smoothingAndDisplay() {
        val t = SpeedTracker()
        assertEquals(36.0, t.onFix(21.0, 105.8, 0, 10f), 1e-6)
        assertEquals(54.0, t.onFix(21.0, 105.8, 1000, 20f), 1e-6)     // 0.5*72 + 0.5*36
        assertEquals(0, SpeedTracker.displayKmh(2.9))
        assertEquals(54, SpeedTracker.displayKmh(54.4))
    }

    @Test
    fun speedFromDistanceWhenNoDopplerSpeed() {
        val t = SpeedTracker(alpha = 1.0)
        t.onFix(LAT0, LON0, 0, null)
        val (lat, lon) = pt(20.0, 0.0)
        assertEquals(72.0, t.onFix(lat, lon, 1000, null), 0.5)
    }

    @Test
    fun rejectsBadFixes() {
        assertTrue(SpeedTracker.accept(10f, 500))
        assertFalse(SpeedTracker.accept(31f, 500))
        assertFalse(SpeedTracker.accept(5f, 3500))
    }

    @Test
    fun alertLevelsAndBeepRepeat() {
        val p = AlertPolicy()
        assertEquals(AlertLevel.NONE, p.level(60, 60, 5))
        assertEquals(AlertLevel.WARN, p.level(61, 60, 5))
        assertEquals(AlertLevel.WARN, p.level(65, 60, 5))
        assertEquals(AlertLevel.OVER, p.level(66, 60, 5))
        assertEquals(AlertLevel.NONE, p.level(null, 60, 5))
        assertTrue(p.shouldBeep(AlertLevel.OVER, 0, 10_000))
        assertFalse(p.shouldBeep(AlertLevel.OVER, 5_000, 10_000))
        assertTrue(p.shouldBeep(AlertLevel.OVER, 10_000, 10_000))
        assertFalse(p.shouldBeep(AlertLevel.WARN, 11_000, 10_000))
        assertTrue(p.shouldBeep(AlertLevel.OVER, 12_000, 10_000))   // re-entering OVER beeps at once
    }

    @Test
    fun limitChangeIgnoresGaps() {
        val p = AlertPolicy()
        assertFalse(p.limitChanged(60))
        assertFalse(p.limitChanged(60))
        assertFalse(p.limitChanged(null))
        assertTrue(p.limitChanged(80))
    }

    @Test fun blinksFromOneKmhOverTheLimit() {
        val p = AlertPolicy()
        assertFalse(OverSpeedBlink.blinks(p.level(60, 60, 5)))  // at the limit
        assertTrue(OverSpeedBlink.blinks(p.level(61, 60, 5)))   // 1 km/h over (yellow)
        assertTrue(OverSpeedBlink.blinks(p.level(66, 60, 5)))   // over tolerance (red)
        assertFalse(OverSpeedBlink.blinks(p.level(null, 60, 5)))
        assertFalse(OverSpeedBlink.dimmed(0)); assertTrue(OverSpeedBlink.dimmed(OverSpeedBlink.PERIOD_MS))
    }
}
