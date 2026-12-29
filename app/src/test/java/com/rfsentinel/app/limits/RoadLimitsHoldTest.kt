package com.rfsentinel.app.limits

import android.content.Context
import android.location.Location
import androidx.test.core.app.ApplicationProvider
import com.rfsentinel.app.limits.RoadLimits.Limit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDateTime

/**
 * [RoadLimits.current] keeps the last known limit where none is found, one for every caller (the map's sign and the
 * service's warnings), and never keeps a school zone's after the zone or its hours stop applying.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = android.app.Application::class)
class RoadLimitsHoldTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    /** The middle of the Tasman Sea: no road in the NSW data. */
    private val seaLat = -34.5
    private val seaLon = 155.5
    /** The Hume Highway at the Lansvale fixed speed camera: on a road in the NSW data. */
    private val humeLat = -33.891365550389
    private val humeLon = 150.965551137835

    /** A 40 school zone, 8:00-9:30 on weekdays all year, a square of ~110 m round a point. */
    private fun zoneAt(lat: Double, lon: Double) = SchoolZones.parse(
        "40|08:00-09:30|2026-01-01:2026-12-31:1-5|" +
            "${lat - 0.0005} ${lon - 0.0005};${lat - 0.0005} ${lon + 0.0005};${lat + 0.0005} ${lon + 0.0005};${lat + 0.0005} ${lon - 0.0005}"
    )!!

    private val mondayMorning = LocalDateTime.of(2026, 3, 2, 8, 30)
    private val mondayNoon = LocalDateTime.of(2026, 3, 2, 12, 0)

    private fun fix(lat: Double, lon: Double) = Location("gps").apply { latitude = lat; longitude = lon; speed = 15f }

    @Before
    fun setUp() {
        SchoolZones.load(ctx) // marks the zones loaded; the test's own replace them
        SchoolZones.use(emptyList())
        RoadLimits.forgetHeld()
    }

    @After
    fun tearDown() {
        SchoolZones.use(emptyList())
        RoadLimits.forgetHeld()
    }

    @Test
    fun aSchoolZoneLimitIsDroppedOnceItsHoursEnd() {
        SchoolZones.use(listOf(zoneAt(seaLat, seaLon)))
        assertEquals(Limit(40, true), RoadLimits.current(ctx, fix(seaLat, seaLon), mondayMorning))
        // Same place, after the zone's hours, no road limit known: nothing, not a held 40.
        assertNull(RoadLimits.current(ctx, fix(seaLat, seaLon), mondayNoon))
    }

    @Test
    fun aSchoolZoneLimitIsDroppedOnceYouLeaveTheZone() {
        SchoolZones.use(listOf(zoneAt(seaLat, seaLon)))
        assertEquals(Limit(40, true), RoadLimits.current(ctx, fix(seaLat, seaLon), mondayMorning))
        assertNull(RoadLimits.current(ctx, fix(seaLat + 0.01, seaLon), mondayMorning))
    }

    @Test
    fun theRoadLimitIsHeldOffTheDataAndAfterASchoolZone() {
        val road = RoadLimits.current(ctx, fix(humeLat, humeLon), mondayNoon)
        assertNotNull("the built-in NSW limits answer on the Hume Highway", road)
        assertFalse(road!!.school); assertFalse(road.held)
        // Off the data: the same limit, held (faded on the sign, still used by the warnings).
        assertEquals(road.copy(held = true), RoadLimits.current(ctx, fix(seaLat, seaLon), mondayNoon))

        // A school zone on the highway, running: its lower limit, fresh.
        SchoolZones.use(listOf(zoneAt(humeLat, humeLon)))
        val school = RoadLimits.current(ctx, fix(humeLat, humeLon), mondayMorning)!!
        assertTrue("school zone below the highway's ${road.kmh}", school.school && school.kmh == 40 && !school.held)
        // Off the data, out of the zone: the highway's own limit is held, never the school zone's 40.
        assertEquals(road.copy(held = true), RoadLimits.current(ctx, fix(seaLat, seaLon), mondayMorning))
    }

    @Test
    fun theRoadsOwnLimitAppliesInTheSchoolHolidays() {
        val road = RoadLimits.current(ctx, fix(humeLat, humeLon), mondayNoon)
        val box = "${humeLat - 0.0005} ${humeLon - 0.0005};${humeLat - 0.0005} ${humeLon + 0.0005};${humeLat + 0.0005} ${humeLon + 0.0005};${humeLat + 0.0005} ${humeLon - 0.0005}"
        SchoolZones.use(listOf(SchoolZones.parse("40|08:00-09:30|2026-10-13:2026-12-17:1-5|$box")!!))
        assertEquals(Limit(40, true), RoadLimits.current(ctx, fix(humeLat, humeLon), LocalDateTime.of(2026, 12, 17, 8, 30)))
        assertEquals(road, RoadLimits.current(ctx, fix(humeLat, humeLon), LocalDateTime.of(2026, 12, 29, 8, 30)))
    }

    @Test
    fun theMapAndTheServiceShareOneHeldLimit() {
        val road = RoadLimits.current(ctx, fix(humeLat, humeLon), mondayNoon)!!
        // Another caller (another Context) that has only ever seen fixes off the data gets the same held limit.
        val other = ctx.createConfigurationContext(ctx.resources.configuration)
        assertEquals(road.copy(held = true), RoadLimits.current(other, fix(seaLat, seaLon), mondayNoon))
    }
}
