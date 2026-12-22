package com.rfsentinel.app.data

import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.limits.RoadLimits
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The passed alerts log's rules: which limit a record keeps, what is logged, and the keep time. */
class PassLogTest {

    @Test
    fun theCamerasOwnLimitComesFirst() {
        assertEquals(PassLog.Limit(60, PassLog.LimitSource.CAMERA), PassLog.chooseLimit(60, RoadLimits.Limit(80, school = false)))
        assertEquals(PassLog.Limit(60, PassLog.LimitSource.CAMERA), PassLog.chooseLimit(60, null))
    }

    @Test
    fun elseTheRoadsLimitMarkedHeldOrSchoolZone() {
        assertEquals(PassLog.Limit(80, PassLog.LimitSource.ROAD), PassLog.chooseLimit(null, RoadLimits.Limit(80, school = false)))
        assertEquals(PassLog.Limit(40, PassLog.LimitSource.SCHOOL_ZONE), PassLog.chooseLimit(null, RoadLimits.Limit(40, school = true)))
        assertEquals(PassLog.Limit(70, PassLog.LimitSource.HELD), PassLog.chooseLimit(null, RoadLimits.Limit(70, school = false, held = true)))
        // A camera mapped with no usable limit (0) falls back to the road's.
        assertEquals(PassLog.Limit(50, PassLog.LimitSource.ROAD), PassLog.chooseLimit(0, RoadLimits.Limit(50, school = false)))
    }

    @Test
    fun noLimitWhenNeitherIsKnown() {
        assertNull(PassLog.chooseLimit(null, null))
        assertNull(PassLog.chooseLimit(null, RoadLimits.Limit(0, school = false)))
    }

    @Test
    fun overOrUnderTheLimit() {
        assertEquals(7, PassLog.overByKmh(66.6f, 60))
        assertEquals(-12, PassLog.overByKmh(48f, 60))
        assertEquals(0, PassLog.overByKmh(60.2f, 60))
        assertNull(PassLog.overByKmh(null, 60))
        assertNull(PassLog.overByKmh(70f, null))
    }

    @Test
    fun whatIsLogged() {
        fun close(source: UpcomingAlerts.Close.Source, what: String) = UpcomingAlerts.Close(source, what)
        assertEquals(PassLog.Type.SPEED_CAMERA, PassLog.typeOf(close(UpcomingAlerts.Close.Source.SPEED_CAMERA, "Speed camera")))
        assertEquals(PassLog.Type.RED_LIGHT_CAMERA, PassLog.typeOf(close(UpcomingAlerts.Close.Source.RED_LIGHT_CAMERA, "Red-light camera")))
        assertEquals(PassLog.Type.WAZE_POLICE, PassLog.typeOf(close(UpcomingAlerts.Close.Source.WAZE_POLICE, "Police")))
        assertEquals(PassLog.Type.WAZE_MOBILE_CAMERA,
            PassLog.typeOf(close(UpcomingAlerts.Close.Source.WAZE_POLICE, UpcomingAlerts.Close.WAZE_MOBILE_CAMERA)))
        assertNull("school zones aren't logged", PassLog.typeOf(close(UpcomingAlerts.Close.Source.SCHOOL_ZONE, "School zone")))
        assertNull("plate readers and other spots have no close info", PassLog.typeOf(null))
    }

    @Test
    fun keepTimeCutoff() {
        val now = 1_800_000_000_000L
        assertNull("Forever keeps everything", PassLog.cutoff(now, 0))
        assertEquals(now - PassLog.DAY_MS, PassLog.cutoff(now, 1))
        assertEquals(now - 14 * PassLog.DAY_MS, PassLog.cutoff(now, 14))
        assertEquals(now - 90 * PassLog.DAY_MS, PassLog.cutoff(now, 90))
    }

    @Test
    fun namesReadBack() {
        PassLog.Type.entries.forEach { assertEquals(it, PassLog.Type.parse(it.name)) }
        PassLog.LimitSource.entries.forEach { assertEquals(it, PassLog.LimitSource.parse(it.name)) }
        assertNull(PassLog.Type.parse("SOMETHING_ELSE"))
        assertNull(PassLog.LimitSource.parse(null))
    }
}
