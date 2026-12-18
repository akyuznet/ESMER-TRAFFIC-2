package com.rfsentinel.app.limits

import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source as Src
import com.rfsentinel.app.util.Beeper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloseWarningTest {
    private val ALL = Src.entries.toSet()

    // A camera on a north-south road at -33.9; 0.0009° of latitude is ~100 m.
    private fun cam(limit: Int? = 60, closest: Double = Double.MAX_VALUE) =
        UpcomingAlerts.Spot("alpr:1", -33.9, 151.0, 0, closest, UpcomingAlerts.Close(UpcomingAlerts.Close.Source.SPEED_CAMERA, "Speed camera", limit))

    @Test
    fun warnsAboutFiveSecondsOutWhenOverTheCamerasLimit() {
        val w = CloseWarning()
        val v = 75f / 3.6f // 75 km/h in a 60
        // ~200 m out: ~9.6 s away, too early.
        assertNull(w.check(listOf(cam()), ALL, -33.9018, 151.0, v, null, 4, 0))
        // ~100 m out: ~4.8 s away.
        val hit = w.check(listOf(cam(closest = 100.0)), ALL, -33.9009, 151.0, v, null, 4, 3_000)
        assertNotNull(hit)
        assertEquals(60, hit!!.second)
        // Once per camera.
        assertNull(w.check(listOf(cam(closest = 60.0)), ALL, -33.90054, 151.0, v, null, 4, 5_000))
    }

    @Test
    fun noWarningWhenWithinTheMarginOrNoLimitKnown() {
        assertNull(CloseWarning().check(listOf(cam()), ALL, -33.9009, 151.0, 63f / 3.6f, null, 4, 0)) // 63 in a 60, margin 4
        assertNull(CloseWarning().check(listOf(cam(limit = null)), ALL, -33.9009, 151.0, 90f / 3.6f, null, 4, 0)) // no limit at all
        // No camera limit: the road's.
        assertNotNull(CloseWarning().check(listOf(cam(limit = null)), ALL, -33.9009, 151.0, 70f / 3.6f, 60, 4, 0))
    }

    @Test
    fun policeAndWazeCountButOtherSpotsDont() {
        val police = UpcomingAlerts.Spot("waze:9", -33.9, 151.0, 0, close = UpcomingAlerts.Close(UpcomingAlerts.Close.Source.WAZE_POLICE, "Police"))
        val hazard = UpcomingAlerts.Spot("waze:8", -33.9, 151.0, 0)
        assertNull(CloseWarning().check(listOf(hazard), ALL, -33.9009, 151.0, 90f / 3.6f, 60, 4, 0))
        assertEquals("waze:9", CloseWarning().check(listOf(hazard, police), ALL, -33.9009, 151.0, 90f / 3.6f, 60, 4, 0)!!.first.key)
    }

    // Settings > Slow down siren for: one switch per kind of spot.
    private fun spot(key: String, source: Src, limit: Int? = 40) =
        UpcomingAlerts.Spot(key, -33.9, 151.0, 0, close = UpcomingAlerts.Close(source, "What", limit))
    private val defaults = setOf(Src.SPEED_CAMERA, Src.RED_LIGHT_CAMERA, Src.WAZE_POLICE) // school zones off

    @Test
    fun eachSwitchCoversOnlyItsOwnKindOfSpot() {
        for (source in Src.entries) {
            val s = spot("k:$source", source)
            // ~100 m out at 90 km/h, limit 40: would warn.
            assertNull("$source off", CloseWarning().check(listOf(s), ALL - source, -33.9009, 151.0, 90f / 3.6f, null, 4, 0))
            assertEquals("$source on", s.key, CloseWarning().check(listOf(s), setOf(source), -33.9009, 151.0, 90f / 3.6f, null, 4, 0)?.first?.key)
        }
        assertNull(CloseWarning().check(Src.entries.map { spot("k:$it", it) }, emptySet(), -33.9009, 151.0, 90f / 3.6f, null, 4, 0))
    }

    @Test
    fun schoolZonesAreLeftAloneByDefaultAndCountAtOnceWhenTurnedOn() {
        val w = CloseWarning()
        val school = spot("school:7", Src.SCHOOL_ZONE)
        assertNull(w.check(listOf(school), defaults, -33.9009, 151.0, 70f / 3.6f, null, 4, 0))
        // Turned on while still approaching: the same zone warns on the next fix (it wasn't counted as warned).
        assertEquals("school:7", w.check(listOf(school), defaults + Src.SCHOOL_ZONE, -33.9008, 151.0, 70f / 3.6f, null, 4, 1_000)?.first?.key)
    }

    @Test
    fun aCameraInASchoolZoneFollowsTheCameraSwitch() {
        val camera = spot("alpr:3", Src.SPEED_CAMERA)
        val redLight = spot("alpr:4", Src.RED_LIGHT_CAMERA)
        val school = spot("school:7", Src.SCHOOL_ZONE)
        // School zones off (the default): the cameras inside it still sound.
        assertEquals("alpr:3", CloseWarning().check(listOf(school, camera), defaults, -33.9009, 151.0, 70f / 3.6f, null, 4, 0)?.first?.key)
        assertEquals("alpr:4", CloseWarning().check(listOf(school, redLight), defaults, -33.9009, 151.0, 70f / 3.6f, null, 4, 0)?.first?.key)
        // Speed cameras off, school zones on: only the zone.
        assertEquals("school:7", CloseWarning().check(listOf(camera, school), setOf(Src.SCHOOL_ZONE), -33.9009, 151.0, 70f / 3.6f, null, 4, 0)?.first?.key)
        // Both off: nothing, even though the camera is in a school zone.
        assertNull(CloseWarning().check(listOf(camera, school), setOf(Src.RED_LIGHT_CAMERA, Src.WAZE_POLICE), -33.9009, 151.0, 70f / 3.6f, null, 4, 0))
    }

    @Test
    fun movingAwayOrCrawlingDoesNotWarn() {
        // Closest was 50 m, now 100 m: passed it.
        assertNull(CloseWarning().check(listOf(cam(closest = 50.0)), ALL, -33.9009, 151.0, 80f / 3.6f, null, 4, 0))
        assertNull(CloseWarning().check(listOf(cam(limit = 10)), ALL, -33.90005, 151.0, 15f / 3.6f, null, 0, 0))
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
