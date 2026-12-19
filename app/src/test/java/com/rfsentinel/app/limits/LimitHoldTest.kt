package com.rfsentinel.app.limits

import com.rfsentinel.app.limits.RoadLimits.Limit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Keeping the last known speed limit while none is found ([LimitHold]). */
class LimitHoldTest {

    @Test
    fun nothingIsHeldBeforeALimitIsFound() {
        val h = LimitHold()
        assertNull(h.update(null))
        assertNull(h.update(null))
    }

    @Test
    fun aFoundLimitIsFreshAndIsHeldWhileNoneIsFound() {
        val h = LimitHold()
        val found = h.update(Limit(60, false))
        assertEquals(Limit(60, false), found)
        assertFalse("a limit found here is not faded", found!!.held)
        val held = h.update(null)
        assertEquals(Limit(60, false, held = true), held)
        assertTrue("the last known one is faded", held!!.held)
        // No time or distance cut-off: still held however many fixes find nothing.
        repeat(1_000) { h.update(null) }
        assertEquals(Limit(60, false, held = true), h.update(null))
    }

    @Test
    fun aNewLimitReplacesTheHeldOne() {
        val h = LimitHold()
        h.update(Limit(60, false))
        assertTrue(h.update(null)!!.held)
        // A different limit found: shown fresh, and it is the one held from now on.
        assertEquals(Limit(80, false), h.update(Limit(80, false)))
        assertEquals(Limit(80, false, held = true), h.update(null))
        // The same limit found again: fresh again.
        assertEquals(Limit(80, false), h.update(Limit(80, false)))
    }

    @Test
    fun aHeldFlagComingInIsNotKept() {
        val h = LimitHold()
        assertFalse(h.update(Limit(50, false, held = true))!!.held)
    }

    @Test
    fun aSchoolZoneLimitIsNeverHeldTheRoadsOwnIs() {
        val h = LimitHold()
        // In a running 40 school zone on a 60 road.
        assertEquals(Limit(40, true), h.update(Limit(40, true), foundRoadKmh = 60))
        // Nothing found: the zone (or its hours) no longer applies. The road's 60 is held, not the 40.
        assertEquals(Limit(60, false, held = true), h.update(null))
        assertEquals(Limit(60, false, held = true), h.update(null))
    }

    @Test
    fun aSchoolZoneWithNoRoadLimitKnownHoldsNothing() {
        val h = LimitHold()
        assertEquals(Limit(40, true), h.update(Limit(40, true), foundRoadKmh = null))
        assertNull(h.update(null))
        assertNull(h.update(null))
    }

    @Test
    fun aSchoolZoneOffTheRoadDataHoldsTheRoadLimitKnownBeforeIt() {
        val h = LimitHold()
        h.update(Limit(70, false))
        // The zone is found, but not the road under it: the 70 from before is still the road's last known limit.
        h.update(Limit(40, true), foundRoadKmh = null)
        assertEquals(Limit(70, false, held = true), h.update(null))
    }

    @Test
    fun theRoadUnderASchoolZoneReplacesAnEarlierRoadLimit() {
        val h = LimitHold()
        h.update(Limit(80, false))
        h.update(Limit(40, true), foundRoadKmh = 60)
        assertEquals(Limit(60, false, held = true), h.update(null))
    }

    @Test
    fun aRoadLimitAfterTheSchoolZoneIsHeldAsUsual() {
        val h = LimitHold()
        h.update(Limit(40, true), foundRoadKmh = 60)
        assertEquals(Limit(60, false), h.update(Limit(60, false))) // the zone's hours ended: the road's own, fresh
        assertEquals(Limit(60, false, held = true), h.update(null))
    }

    @Test
    fun clearForgetsEverything() {
        val h = LimitHold()
        h.update(Limit(40, true), foundRoadKmh = 60)
        h.clear()
        assertNull(h.update(null))
    }
}
