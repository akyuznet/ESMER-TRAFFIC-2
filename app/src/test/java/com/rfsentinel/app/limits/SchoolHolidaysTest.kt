package com.rfsentinel.app.limits

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.util.TimeZone

/** The shipped zones on real NSW dates ([SchoolCalendar]): closed schools mean no school zone. */
class SchoolHolidaysTest {
    private val zones = listOf("src/main/assets/", "app/src/main/assets/").map { File(it + SchoolZones.ASSET) }.first { it.exists() }
        .useLines { lines -> lines.mapNotNull { SchoolZones.parse(it) }.toList() }.also { SchoolZones.use(it) }
    private val deviceZone = TimeZone.getDefault()

    /** A Newcastle zone (the file's first), 8:00-9:30 and 14:30-16:00, and one in Broken Hill. */
    private val east = zones[0]
    private val west = zones.first { it.south in -32.0..-31.9 && it.west in 141.4..141.5 }

    @After
    fun tearDown() {
        TimeZone.setDefault(deviceZone)
        SchoolZones.use(emptyList())
    }

    private fun SchoolZones.Zone.morning(date: String) = runningAt(LocalDate.parse(date).atTime(8, 30))
    private fun on(date: String) = assertTrue("$date is a school day", east.morning(date))
    private fun off(date: String) = assertFalse("$date is not a school day", east.morning(date))

    @Test
    fun nothingRunsInTheSummerHolidays() {
        // Reported 29 Dec 2026: school zone alerts with the schools closed.
        var day = LocalDate.of(2026, 12, 18)
        while (day < LocalDate.of(2027, 1, 28)) {
            for (time in listOf(day.atTime(8, 30), day.atTime(15, 0))) assertEquals("$time", 0, zones.count { it.runningAt(time) })
            day = day.plusDays(1)
        }
        val time = LocalDateTime.of(2026, 12, 29, 8, 30)
        assertNull(SchoolZones.limitAt(east.lats[0], east.lons[0], time))
        assertNull(SchoolZoneWatch().check(east.lats[0], east.lons[0], null, 0f, time, 0))
        assertEquals("Not active · next: Thu 28 Jan, 8:00 am", SchoolZones.now(east, time))
        assertTrue(SchoolZones.describe(east, time).contains("28 Jan - 9 Apr 2027"))
    }

    @Test
    fun firstAndLastDaysOfTerms() {
        on("2026-12-17"); off("2026-12-18")
        off("2027-01-27"); on("2027-01-28")
        on("2027-04-09"); off("2027-04-12")
        on("2027-07-02"); off("2027-07-05")
        on("2027-09-24"); off("2027-09-27"); off("2027-10-08"); on("2027-10-11")
        off("2028-01-28"); on("2028-01-31")
        on("2030-12-19"); off("2030-12-20"); off("2031-01-27")
    }

    @Test
    fun developmentDaysCount() {
        for (d in listOf("2026-10-12", "2027-01-28", "2027-02-02", "2027-04-27", "2027-04-28", "2027-07-19", "2027-12-20")) on(d)
        off("2027-12-21")
    }

    @Test
    fun publicHolidaysAndWeekendsDont() {
        for (d in listOf("2026-06-08", "2027-01-26", "2027-03-26", "2027-03-29", "2027-04-26", "2027-06-14", "2027-10-04", "2028-04-25", "2029-04-02")) off(d)
        on("2027-03-25"); on("2027-03-30"); on("2027-06-15")
        off("2027-03-06"); off("2027-03-07")
    }

    @Test
    fun aSchoolDayRunsInItsHoursOnly() {
        val day = LocalDate.of(2027, 3, 3)
        for ((h, m) in listOf(8 to 0, 9 to 29, 14 to 30, 15 to 59)) assertTrue("$h:$m", east.runningAt(day.atTime(h, m)))
        for ((h, m) in listOf(7 to 59, 9 to 30, 12 to 0, 14 to 29, 16 to 0)) assertFalse("$h:$m", east.runningAt(day.atTime(h, m)))
        assertEquals(40, SchoolZones.limitAt(east.lats[0], east.lons[0], day.atTime(8, 30)))
        assertNotNull(SchoolZoneWatch().check(east.lats[0], east.lons[0], null, 0f, day.atTime(8, 30), 0))
    }

    @Test
    fun pastTheCalendarEveryWeekdayRuns() {
        on("2031-01-28"); on("2031-07-14")
        off("2031-02-01")
        assertEquals(LocalDate.of(2030, 12, 19), SchoolZones.datesUntil)
        // Unless Transport for NSW's own dates reach that far.
        val z = SchoolZones.parse("40|08:00-09:30|2031-02-03:2031-04-10:1-5;2031-04-28:2031-07-04:1-5|-33.0 151.0;-33.0 151.001;-33.001 151.001")!!
        assertTrue(z.morning("2031-02-03")); assertFalse(z.morning("2031-04-15"))
    }

    @Test
    fun theWesternDivisionStartsAWeekLater() {
        assertEquals(134, zones.count { it.western })
        assertTrue(west.western); assertFalse(east.western)
        assertFalse(west.morning("2027-02-03")); assertTrue(west.morning("2027-02-04"))
        assertTrue(west.morning("2027-05-03")); assertFalse(west.morning("2026-12-29"))
        // The feed's copy of December 2026 has the two dates the right way round: still the smaller group.
        val shape = "-33.0 151.0;-33.0 151.001;-33.001 151.001"
        val feed = List(3) { SchoolZones.parse("40|08:00-09:30|2026-02-02:2026-04-02:1-5|$shape")!! } +
            SchoolZones.parse("40|08:00-09:30|2026-02-09:2026-04-02:1-5|$shape")!!
        SchoolZones.use(feed)
        assertEquals(listOf(false, false, false, true), feed.map { it.western })
    }

    @Test
    fun theZonesClockNotTheDevices() {
        val at = Instant.parse("2027-03-02T21:15:00Z") // Wed 3 Mar, 8:15 am in Sydney, 7:45 am in Broken Hill
        for (device in listOf("UTC", "America/Los_Angeles", "Australia/Perth", "Australia/Sydney")) {
            TimeZone.setDefault(TimeZone.getTimeZone(device))
            assertEquals(LocalDateTime.of(2027, 3, 3, 8, 15), SchoolZones.localTime(east.south, east.west, at))
            assertEquals(LocalDateTime.of(2027, 3, 3, 7, 45), SchoolZones.localTime(west.south, west.west, at))
        }
        assertTrue(east.runningAt(SchoolZones.localTime(east.south, east.west, at)))
        assertFalse(west.runningAt(SchoolZones.localTime(west.south, west.west, at)))
        // No daylight saving in winter: 8:15 am is 22:15 UTC.
        assertEquals(8, SchoolZones.localTime(east.south, east.west, Instant.parse("2027-06-01T22:15:00Z")).hour)
    }
}
