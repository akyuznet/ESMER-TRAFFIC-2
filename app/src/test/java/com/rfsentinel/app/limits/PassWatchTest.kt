package com.rfsentinel.app.limits

import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.data.PassLog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos

/** The passed alerts log's pass detection: one record at the closest approach, none when not passed, no duplicates. */
class PassWatchTest {
    private val camLat = -33.8
    private val camLon = 151.0

    /** A point [northM] metres north and [eastM] metres east of the camera. */
    private fun at(northM: Double, eastM: Double = 0.0) =
        (camLat + northM / 111_195.0) to (camLon + eastM / (111_195.0 * cos(Math.toRadians(camLat))))

    private fun camera(limit: Int? = 60, key: String = "cam:1", lat: Double = camLat, lon: Double = camLon) =
        UpcomingAlerts.Spot(key, lat, lon, 0L, close = UpcomingAlerts.Close(UpcomingAlerts.Close.Source.SPEED_CAMERA, "Speed camera", limit))

    private val noRoad: () -> RoadLimits.Limit? = { null }

    /** Drives north past the spots, [eastM] beside them, a fix every [stepS] s at [speedMs]; the passes, with the fix they came at. */
    private fun drive(w: PassWatch, spots: List<UpcomingAlerts.Spot>, from: Double, to: Double, stepM: Double, eastM: Double,
                      startMs: Long = 0L, stepS: Long = 1, speedAt: (Double) -> Float = { 20f },
                      roadLimit: () -> RoadLimits.Limit? = noRoad): List<Pair<Double, PassWatch.Pass>> {
        val out = ArrayList<Pair<Double, PassWatch.Pass>>()
        var y = from
        var t = startMs
        while (if (stepM > 0) y <= to else y >= to) {
            val (lat, lon) = at(y, eastM)
            w.onFix(spots, lat, lon, speedAt(y), t, roadLimit).forEach { out += y to it }
            y += stepM; t += stepS * 1000
        }
        return out
    }

    @Test
    fun oneRecordAtTheClosestApproachNotWhenItWarned() {
        val w = PassWatch()
        // 72 km/h, 25 m/s (90 km/h) only at the fix right beside the camera.
        val passes = drive(w, listOf(camera()), -400.0, 400.0, 20.0, 10.0, speedAt = { if (it == 0.0) 25f else 20f })
        assertEquals(1, passes.size)
        val (y, p) = passes[0]
        assertTrue("recorded once moving away, not at the warning ($y)", y in 30.0..60.0)
        assertEquals("the time of the closest fix", 20_000L, p.time)
        assertEquals(90f, p.speedKmh!!, 0.01f)
        assertEquals(10.0, p.closestM, 1.0)
        assertEquals(PassLog.Type.SPEED_CAMERA, p.target.type)
        assertEquals(PassLog.Limit(60, PassLog.LimitSource.CAMERA), p.limit)
    }

    @Test
    fun aSparseFixStillPassesAlongTheLineBetweenFixes() {
        val w = PassWatch()
        // Fixes 120 m apart: the nearest is 60 m off, but the road ran 5 m from the camera.
        val passes = drive(w, listOf(camera()), -300.0, 300.0, 120.0, 5.0)
        assertEquals(1, passes.size)
        assertEquals(5.0, passes[0].second.closestM, 1.0)
    }

    @Test
    fun fixesTooFarApartInTimeAreNotJoined() {
        val w = PassWatch()
        // The same fixes, but 100 s apart: the GPS was gone, so nothing says you drove right past it.
        val passes = drive(w, listOf(camera()), -300.0, 300.0, 120.0, 5.0, stepS = 100)
        assertTrue(passes.isEmpty())
    }

    @Test
    fun noRecordWhenTheSpotWasNeverPassed() {
        val w = PassWatch()
        val spots = listOf(camera())
        // Warned 400 m out, got to 200 m, then turned off east and drove away.
        assertTrue(drive(w, spots, -400.0, -200.0, 20.0, 0.0).isEmpty())
        var t = 11_000L
        var east = 0.0
        while (east <= 2_000.0) {
            val (lat, lon) = at(-200.0, east)
            // The warning list lets it go once you're 30 m further than your closest (UpcomingAlerts.PASSED_M).
            val listed = if (east < 100.0) spots else emptyList()
            assertTrue(w.onFix(listed, lat, lon, 20f, t, noRoad).isEmpty())
            east += 20.0; t += 1_000
        }
        assertEquals("forgotten once far away", 0, w.watching)
    }

    @Test
    fun lingeringNearItOrTurningBackDoesNotLogItTwice() {
        val w = PassWatch()
        val spots = listOf(camera())
        assertEquals(1, drive(w, spots, -200.0, 60.0, 20.0, 5.0).size)
        // Stuck in a jam just past it, the GPS wandering, for ten minutes; the spot is still listed.
        var t = 100_000L
        repeat(600) { i ->
            val (lat, lon) = at(40.0 + (i % 7) * 4.0 - 12.0, 5.0 + (i % 3))
            assertTrue(w.onFix(spots, lat, lon, 0f, t, noRoad).isEmpty())
            t += 1_000
        }
        // Turns round and drives back past it, never more than 300 m away.
        assertTrue(drive(w, spots, 200.0, -200.0, -20.0, 5.0, startMs = t).isEmpty())
    }

    @Test
    fun passingAgainAfterGoingAwayLogsItAgain() {
        val w = PassWatch()
        val spots = listOf(camera())
        assertEquals(1, drive(w, spots, -200.0, 400.0, 20.0, 5.0).size)
        // Back the other way, from 400 m out (beyond the 300 m re-arm): a second pass.
        assertEquals(1, drive(w, spots, 400.0, -200.0, -20.0, 5.0, startMs = 100_000L).size)
    }

    @Test
    fun spotsThatAreNotLoggedAreIgnored() {
        val w = PassWatch()
        val school = UpcomingAlerts.Spot("school:1", camLat, camLon, 0L,
            close = UpcomingAlerts.Close(UpcomingAlerts.Close.Source.SCHOOL_ZONE, "School zone", 40))
        val plate = UpcomingAlerts.Spot("alpr:node/1", camLat, camLon, 0L) // plate readers, off-road spots: no close info
        assertTrue(drive(w, listOf(school, plate), -200.0, 200.0, 20.0, 0.0).isEmpty())
        assertEquals(0, w.watching)
    }

    @Test
    fun theRoadLimitIsAskedOnlyNearAndOncePerFix() {
        val w = PassWatch()
        var asked = 0
        val road = { asked++; RoadLimits.Limit(50, school = false) }
        // Two cameras with no limit of their own, 30 m apart, and one with its own limit.
        val spots = listOf(camera(null, "cam:a"), camera(null, "cam:b", lat = camLat + 30 / 111_195.0), camera(80, "cam:c"))
        val passes = drive(w, spots, -1_000.0, 400.0, 20.0, 5.0, roadLimit = road)
        assertEquals(3, passes.size)
        // From 150 m before to the closest fix of the second camera: at most one question a fix, none far out.
        assertTrue("asked $asked times", asked in 1..12)
        assertEquals(PassLog.Limit(50, PassLog.LimitSource.ROAD), passes.first { it.second.target.key == "cam:a" }.second.limit)
        assertEquals(PassLog.Limit(80, PassLog.LimitSource.CAMERA), passes.first { it.second.target.key == "cam:c" }.second.limit)
    }

    @Test
    fun aCameraWithItsOwnLimitNeverAsksTheRoad() {
        val w = PassWatch()
        var asked = 0
        drive(w, listOf(camera(60)), -400.0, 400.0, 20.0, 5.0, roadLimit = { asked++; null })
        assertEquals(0, asked)
    }

    @Test
    fun aHeldRoadLimitIsKeptAsHeld() {
        val w = PassWatch()
        val passes = drive(w, listOf(camera(null)), -300.0, 300.0, 20.0, 5.0,
            roadLimit = { RoadLimits.Limit(70, school = false, held = true) })
        assertEquals(PassLog.Limit(70, PassLog.LimitSource.HELD), passes.single().second.limit)
    }

    @Test
    fun noLimitKnownGivesNone() {
        val w = PassWatch()
        val passes = drive(w, listOf(camera(null)), -300.0, 300.0, 20.0, 5.0)
        assertNull(passes.single().second.limit)
    }

    @Test
    fun wazeReportsAreLoggedByKindWithTheirStreet() {
        val w = PassWatch()
        fun waze(id: String, what: String, north: Double) = UpcomingAlerts.Spot("waze:$id", camLat + north / 111_195.0, camLon, 0L,
            close = UpcomingAlerts.Close(UpcomingAlerts.Close.Source.WAZE_POLICE, what))
        val spots = listOf(waze("p", "Police", 0.0), waze("m", UpcomingAlerts.Close.WAZE_MOBILE_CAMERA, 500.0))
        val passes = ArrayList<PassWatch.Pass>()
        var y = -300.0; var t = 0L
        while (y <= 900.0) {
            val (lat, lon) = at(y, 5.0)
            passes += w.onFix(spots, lat, lon, 15f, t, noRoad) { key -> "Street of $key" }
            y += 20.0; t += 1_000
        }
        assertEquals(listOf(PassLog.Type.WAZE_POLICE, PassLog.Type.WAZE_MOBILE_CAMERA), passes.map { it.target.type })
        assertEquals("Street of waze:p", passes[0].target.road)
    }

    @Test
    fun clearForgetsWhatWasWatched() {
        val w = PassWatch()
        drive(w, listOf(camera()), -400.0, -100.0, 20.0, 0.0)
        assertEquals(1, w.watching)
        w.clear()
        assertEquals(0, w.watching)
    }

    @Test
    fun segmentDistance() {
        // A line from 100 m south to 100 m north, 8 m east of the spot: 8 m at its nearest.
        val (aLat, aLon) = at(-100.0, 8.0)
        val (bLat, bLon) = at(100.0, 8.0)
        assertEquals(8.0, PassWatch.segmentM(aLat, aLon, bLat, bLon, camLat, camLon), 0.5)
        // Both ends south of it: the nearest end.
        val (cLat, cLon) = at(-50.0, 0.0)
        assertEquals(50.0, PassWatch.segmentM(aLat, aLon, cLat, cLon, camLat, camLon), 1.0)
    }
}
