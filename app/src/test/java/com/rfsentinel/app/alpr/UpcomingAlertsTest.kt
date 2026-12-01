package com.rfsentinel.app.alpr

import com.rfsentinel.app.ui.Ripple
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UpcomingAlertsTest {
    @After fun tidy() = UpcomingAlerts.clear()

    @Test
    fun aSpotStaysWhileYouApproachAndGoesOnceYouPassIt() {
        // A camera on a north-south road; you drive north towards it and past it.
        UpcomingAlerts.add("alpr:1", -33.9000, 151.0000, now = 0)
        UpcomingAlerts.onFix(-33.9040, 151.0, now = 1_000)  // ~445 m before
        UpcomingAlerts.onFix(-33.9010, 151.0, now = 10_000) // ~110 m before
        UpcomingAlerts.onFix(-33.9001, 151.0, now = 15_000) // ~11 m before
        assertEquals(1, UpcomingAlerts.current(16_000).size)
        UpcomingAlerts.onFix(-33.8998, 151.0, now = 17_000) // ~22 m past: not yet 30 m further than the closest
        assertEquals(1, UpcomingAlerts.current(17_000).size)
        UpcomingAlerts.onFix(-33.8995, 151.0, now = 18_000) // ~55 m past
        assertTrue(UpcomingAlerts.current(18_000).isEmpty())
        // Still listed behind you a second later: it doesn't start again.
        UpcomingAlerts.add("alpr:1", -33.9000, 151.0000, now = 19_000)
        assertTrue(UpcomingAlerts.current(19_000).isEmpty())
    }

    @Test
    fun addingAgainKeepsTheSameWave() {
        UpcomingAlerts.add("waze:2", -33.9, 151.0, now = 0)
        UpcomingAlerts.add("waze:2", -33.9, 151.0, now = 60_000)
        assertEquals(0L, UpcomingAlerts.current(60_000).single().since)
    }

    @Test
    fun aSpotNeverReachedGoesAfterThreeMinutes() {
        UpcomingAlerts.add("waze:1", -33.9, 151.0, now = 0)
        assertEquals(1, UpcomingAlerts.current(UpcomingAlerts.MAX_MS).size)
        assertTrue(UpcomingAlerts.current(UpcomingAlerts.MAX_MS + 1).isEmpty())
    }

    @Test
    fun ringsGrowAndFadeEvenlySpaced() {
        val phases = (0 until Ripple.RINGS).map { Ripple.phase(it, 0) }
        assertEquals(listOf(0f, 1f / 3, 2f / 3).map { (it * 1000).toInt() }, phases.map { (it * 1000).toInt() })
        assertTrue(Ripple.radiusDp(0.9f) > Ripple.radiusDp(0.1f))
        assertTrue(Ripple.edgeAlpha(0.9f) < Ripple.edgeAlpha(0.1f))
        assertEquals(0f, Ripple.fillAlpha(1f), 0.0001f)
    }

    @Test
    fun aQuietSpotStartsWatchingForTheCloseWarningOnceItIsOnYourRoad() {
        UpcomingAlerts.add("alpr:2", -33.9, 151.0, now = 0) // off your road: waves, no close warning
        assertTrue(!UpcomingAlerts.anyClose())
        UpcomingAlerts.setClose("alpr:2", UpcomingAlerts.Close("Speed camera", 60))
        assertTrue(UpcomingAlerts.anyClose())
        UpcomingAlerts.setClose("alpr:missing", UpcomingAlerts.Close("Police")) // not waving: nothing to change
        assertEquals(1, UpcomingAlerts.current(1_000).size)
    }
}
