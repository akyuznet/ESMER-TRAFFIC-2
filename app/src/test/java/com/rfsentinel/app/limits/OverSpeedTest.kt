package com.rfsentinel.app.limits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileChannel
import java.time.LocalDateTime

class OverSpeedTest {

    @Test
    fun warnsOnlyWhenOverByMoreThanTheMarginForFourSeconds() {
        val o = OverSpeed()
        // 63 in a 60 with a 4 km/h margin: not over.
        assertFalse(o.shouldAlert(63f, 60, 4, 0))
        assertFalse(o.shouldAlert(63f, 60, 4, 10_000))
        // 65 in a 60: over, but not yet for 4 s.
        assertFalse(o.shouldAlert(65f, 60, 4, 20_000))
        assertFalse(o.shouldAlert(65f, 60, 4, 22_000))
        assertTrue(o.shouldAlert(65f, 60, 4, 24_000))
        // Still over: quiet for a minute, then again.
        assertFalse(o.shouldAlert(66f, 60, 4, 40_000))
        assertTrue(o.shouldAlert(66f, 60, 4, 84_000))
    }

    @Test
    fun marginOfZeroWarnsJustOverTheLimit() {
        val o = OverSpeed()
        assertFalse(o.shouldAlert(60f, 60, 0, 0))
        assertFalse(o.shouldAlert(61f, 60, 0, 1_000))
        assertTrue(o.shouldAlert(61f, 60, 0, 5_000))
    }

    @Test
    fun aSpikeOrAnUnknownLimitDoesNotWarn() {
        val o = OverSpeed()
        assertFalse(o.shouldAlert(80f, 60, 4, 0))
        assertFalse(o.shouldAlert(55f, 60, 4, 2_000)) // back under: the 4 s start again
        assertFalse(o.shouldAlert(80f, 60, 4, 3_000))
        assertFalse(o.shouldAlert(80f, 60, 4, 6_000))
        assertFalse(o.shouldAlert(150f, 0, 4, 20_000)) // no limit known
    }

    @Test
    fun noWarningBelowTheMinimumSpeed() {
        val o = OverSpeed()
        // 30 in a 10 zone (car park), minimum 40: never.
        assertFalse(o.shouldAlert(30f, 10, 4, 0, minSpeedKmh = 40))
        assertFalse(o.shouldAlert(30f, 10, 4, 10_000, minSpeedKmh = 40))
        // 45 in a 40, margin 4, minimum 40: warns after 4 s.
        assertFalse(o.shouldAlert(45f, 40, 4, 20_000, minSpeedKmh = 40))
        assertTrue(o.shouldAlert(45f, 40, 4, 24_000, minSpeedKmh = 40))
        // Minimum 0 is off: 30 in a 10 warns.
        val p = OverSpeed()
        assertFalse(p.shouldAlert(30f, 10, 4, 0, minSpeedKmh = 0))
        assertTrue(p.shouldAlert(30f, 10, 4, 4_000, minSpeedKmh = 0))
    }

    @Test
    fun aLowerLimitWarnsAgainAtOnce() {
        val o = OverSpeed()
        assertFalse(o.shouldAlert(70f, 60, 4, 0))
        assertTrue(o.shouldAlert(70f, 60, 4, 4_000))
        // Into a 40 school zone 10 s later: no minute's wait.
        assertTrue(o.shouldAlert(60f, 40, 4, 14_000))
    }

    @Test
    fun phrases() {
        assertEquals("Speed limit 60", RoadLimits.phrase(RoadLimits.Limit(60, false)))
        assertEquals("School zone, speed limit 40", RoadLimits.phrase(RoadLimits.Limit(40, true)))
        assertEquals("Over the speed limit", RoadLimits.phrase(RoadLimits.Limit(45, false)))
    }

    @Test
    fun schoolZoneRunsInItsHoursOnTermDays() {
        val z = SchoolZones.parse("40|08:00-09:30,14:30-16:00|2026-02-09:2026-04-02:1-5;2026-04-22:2026-07-03:1-5|-33.0 151.0;-33.0 151.001;-33.001 151.001;-33.001 151.0")
        assertNotNull(z)
        z!!
        assertTrue(z.runningAt(LocalDateTime.of(2026, 3, 2, 8, 30)))   // Monday in term, morning window
        assertFalse(z.runningAt(LocalDateTime.of(2026, 3, 2, 12, 0)))  // between windows
        assertFalse(z.runningAt(LocalDateTime.of(2026, 3, 7, 8, 30)))  // Saturday
        assertFalse(z.runningAt(LocalDateTime.of(2026, 4, 13, 8, 30))) // school holidays between the two terms
        assertTrue(z.runningAt(LocalDateTime.of(2026, 8, 3, 8, 30)))   // after the last term: every weekday, to be safe
        assertTrue(z.contains(-33.0005, 151.0005))
        assertFalse(z.contains(-33.01, 151.0005))
        SchoolZones.use(listOf(z))
        assertEquals(40, SchoolZones.limitAt(-33.0005, 151.0005, LocalDateTime.of(2026, 3, 2, 15, 0)))
        assertNull(SchoolZones.limitAt(-33.0005, 151.0005, LocalDateTime.of(2026, 3, 2, 17, 0)))
        SchoolZones.use(emptyList())
    }

    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name").map { File(it) }.first { it.exists() }

    @Test
    fun builtInNswLimitsAnswerOnARoad() {
        val f = asset(NswSpeedLimits.ASSET)
        val limits = RandomAccessFile(f, "r").use { NswSpeedLimits(it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length())) }
        assertTrue(limits.tileCount > 1000)
        // The Hume Highway at the Lansvale fixed speed camera (Transport for NSW 9546).
        val hume = limits.limitAt(-33.891365550389, 150.965551137835)
        assertNotNull(hume)
        assertTrue("Hume Highway limit $hume", hume!! in 40..110)
        // The middle of the Tasman Sea: no road.
        assertNull(limits.limitAt(-34.5, 155.5))
    }

    @Test
    fun builtInSchoolZonesParse() {
        val zones = asset(SchoolZones.ASSET).useLines { lines -> lines.mapNotNull { SchoolZones.parse(it) }.toList() }
        assertTrue("school zones: ${zones.size}", zones.size > 3000)
        assertTrue(zones.all { it.limitKmh in 5..130 })
    }
}
