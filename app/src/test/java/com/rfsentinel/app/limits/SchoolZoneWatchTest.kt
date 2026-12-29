package com.rfsentinel.app.limits

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class SchoolZoneWatchTest {
    // A zone ~110 m tall around -33.0, 151.0; term 4 2026 to 17 Dec (from 12 Oct, a development day, in the official calendar).
    private val zone = SchoolZones.parse("40|08:00-09:30,14:30-16:00|2026-10-13:2026-12-17:1-5|-33.0 151.0;-33.0 151.001;-33.001 151.001;-33.001 151.0")!!
        .also { SchoolZones.use(listOf(it)) }
    private val tuesdayMorning = LocalDateTime.of(2026, 12, 1, 8, 20)

    @Test
    fun warnsAheadThenNotAgainInside() {
        val w = SchoolZoneWatch()
        // Driving north at 50 km/h, ~150 m south of the zone: ahead in 12 s reach (~167 m).
        val ahead = w.check(-33.00235, 151.0005, 0.0, 50f / 3.6f, tuesdayMorning, 0) { la, lo -> SchoolZones.activeAt(la, lo, tuesdayMorning) }
        assertNotNull(ahead)
        assertFalse(ahead!!.inside)
        // Inside it a bit later: no second warning.
        assertNull(w.check(-33.0005, 151.0005, 0.0, 50f / 3.6f, tuesdayMorning, 10_000) { la, lo -> SchoolZones.activeAt(la, lo, tuesdayMorning) })
    }

    @Test
    fun quietOutsideItsHoursAndInTheHolidays() {
        val w = SchoolZoneWatch()
        val noon = LocalDateTime.of(2026, 12, 1, 12, 0)
        assertNull(w.check(-33.0005, 151.0005, null, 0f, noon, 0) { la, lo -> SchoolZones.activeAt(la, lo, noon) })
        val saturday = LocalDateTime.of(2026, 12, 5, 8, 30)
        assertNull(w.check(-33.0005, 151.0005, null, 0f, saturday, 0) { la, lo -> SchoolZones.activeAt(la, lo, saturday) })
        assertNotNull(w.check(-33.0005, 151.0005, null, 0f, tuesdayMorning, 0) { la, lo -> SchoolZones.activeAt(la, lo, tuesdayMorning) })
    }

    @Test
    fun timeline() {
        assertEquals("Active now, until 9:30 am", SchoolZones.now(zone, tuesdayMorning))
        assertEquals("Not active · next: today, 2:30 pm", SchoolZones.now(zone, LocalDateTime.of(2026, 12, 1, 12, 0)))
        assertEquals("Not active · next: Mon 7 Dec, 8:00 am", SchoolZones.now(zone, LocalDateTime.of(2026, 12, 4, 17, 0)))
        assertEquals("8:00 am - 9:30 am and 2:30 pm - 4:00 pm", SchoolZones.hours(zone))
        val d = SchoolZones.describe(zone, tuesdayMorning)
        assertTrue(d, d.contains("12 Oct - 17 Dec 2026"))
        assertEquals(1, SchoolZones.inBox(-33.01, 150.99, -32.99, 151.01).size)
    }
}
