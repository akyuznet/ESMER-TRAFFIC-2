package com.rfsentinel.app.limits

import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.util.Beeper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloseWarningTest {
    // A camera on a north-south road at -33.9; 0.0009° of latitude is ~100 m.
    private fun cam(limit: Int? = 60, closest: Double = Double.MAX_VALUE) =
        UpcomingAlerts.Spot("alpr:1", -33.9, 151.0, 0, closest, UpcomingAlerts.Close("Speed camera", limit))

    @Test
    fun warnsAboutFiveSecondsOutWhenOverTheCamerasLimit() {
        val w = CloseWarning()
        val v = 75f / 3.6f // 75 km/h in a 60
        // ~200 m out: ~9.6 s away, too early.
        assertNull(w.check(listOf(cam()), -33.9018, 151.0, v, null, 4, 0))
        // ~100 m out: ~4.8 s away.
        val hit = w.check(listOf(cam(closest = 100.0)), -33.9009, 151.0, v, null, 4, 3_000)
        assertNotNull(hit)
        assertEquals(60, hit!!.second)
        // Once per camera.
        assertNull(w.check(listOf(cam(closest = 60.0)), -33.90054, 151.0, v, null, 4, 5_000))
    }

    @Test
    fun noWarningWhenWithinTheMarginOrNoLimitKnown() {
        assertNull(CloseWarning().check(listOf(cam()), -33.9009, 151.0, 63f / 3.6f, null, 4, 0)) // 63 in a 60, margin 4
        assertNull(CloseWarning().check(listOf(cam(limit = null)), -33.9009, 151.0, 90f / 3.6f, null, 4, 0)) // no limit at all
        // No camera limit: the road's.
        assertNotNull(CloseWarning().check(listOf(cam(limit = null)), -33.9009, 151.0, 70f / 3.6f, 60, 4, 0))
    }

    @Test
    fun policeAndWazeCountButOtherSpotsDont() {
        val police = UpcomingAlerts.Spot("waze:9", -33.9, 151.0, 0, close = UpcomingAlerts.Close("Police"))
        val hazard = UpcomingAlerts.Spot("waze:8", -33.9, 151.0, 0)
        assertNull(CloseWarning().check(listOf(hazard), -33.9009, 151.0, 90f / 3.6f, 60, 4, 0))
        assertEquals("waze:9", CloseWarning().check(listOf(hazard, police), -33.9009, 151.0, 90f / 3.6f, 60, 4, 0)!!.first.key)
    }

    @Test
    fun movingAwayOrCrawlingDoesNotWarn() {
        // Closest was 50 m, now 100 m: passed it.
        assertNull(CloseWarning().check(listOf(cam(closest = 50.0)), -33.9009, 151.0, 80f / 3.6f, null, 4, 0))
        assertNull(CloseWarning().check(listOf(cam(limit = 10)), -33.90005, 151.0, 15f / 3.6f, null, 0, 0))
    }

    @Test
    fun theAlarmIsLouderThanTheOtherSounds() {
        val alarm = Beeper.tonePcm(Beeper.urgentAlarm, level = 0.98, bright = true).maxOf { kotlin.math.abs(it.toInt()) }
        val beeps = Beeper.pcm(Beeper.pattern(3, false)).maxOf { kotlin.math.abs(it.toInt()) }
        val calm = Beeper.calmPcm(3).maxOf { kotlin.math.abs(it.toInt()) }
        assertTrue("alarm $alarm, beeps $beeps", alarm > beeps)
        assertTrue(alarm > calm)
        fun rms(pcm: ShortArray) = kotlin.math.sqrt(pcm.sumOf { it.toDouble() * it } / pcm.size)
        val alarmRms = rms(Beeper.tonePcm(Beeper.urgentAlarm, level = 0.98, bright = true))
        val beepRms = rms(Beeper.tonePcm(listOf(Beeper.Tone(500, 1500.0))))
        assertTrue("alarm rms $alarmRms, sine rms $beepRms", alarmRms > beepRms * 1.3)
    }
}
