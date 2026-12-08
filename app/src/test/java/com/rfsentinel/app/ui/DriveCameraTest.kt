package com.rfsentinel.app.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The 3D driving view's camera: close and flatter in town, wider and tilted further at speed, arrow low on the screen. */
class DriveCameraTest {

    @Test
    fun speedZoomReaimsOnlyForABigEnoughChangeAndNotTooOften() {
        assertTrue(MapFragment.reaimZoom(16.0, 16.3, 3_000))
        assertTrue(MapFragment.reaimZoom(15.0, 14.7, 60_000))
        assertFalse(MapFragment.reaimZoom(16.0, 16.2, 60_000))
        assertFalse(MapFragment.reaimZoom(16.0, 17.0, 2_999))
    }

    @Test
    fun zoomAndTiltFollowTheSpeed() {
        assertEquals(17.0, MapFragment.zoomFor(0f), 1e-9)
        assertEquals(17.0, MapFragment.zoomFor(30f), 1e-9)
        assertEquals(15.4, MapFragment.zoomFor(130f), 1e-9)
        assertEquals(50.0, MapFragment.tiltFor(10f), 1e-9)
        assertEquals(60.0, MapFragment.tiltFor(120f), 1e-9)
        // Smooth in between: never a jump.
        var z = MapFragment.zoomFor(30f); var t = MapFragment.tiltFor(30f)
        for (kmh in 31..110) {
            val nz = MapFragment.zoomFor(kmh.toFloat()); val nt = MapFragment.tiltFor(kmh.toFloat())
            assertTrue(nz <= z && z - nz < 0.05); assertTrue(nt >= t && nt - t < 0.2)
            z = nz; t = nt
        }
    }

    @Test
    fun theDefaultZoomSetsTheWholeCurve() {
        assertEquals(16.0, MapFragment.zoomFor(0f, 16.0), 1e-9)
        assertEquals(14.4, MapFragment.zoomFor(130f, 16.0), 1e-9)
        assertEquals(MapFragment.zoomFor(50f), MapFragment.zoomFor(50f, 17.0), 1e-9)
    }

    @Test
    fun theAngleIsSetByTheUserAndNeverPastTheEnginesLimit() {
        assertEquals(40.0, MapFragment.tiltFor(0f, 40.0), 1e-9)
        assertEquals(50.0, MapFragment.tiltFor(130f, 40.0), 1e-9)
        assertEquals(60.0, MapFragment.tiltFor(130f, 58.0), 1e-9)
        assertEquals(60.0, MapFragment.tiltFor(0f, 80.0), 1e-9) // a Mapbox angle kept after switching to OpenFreeMap
        assertEquals(85.0, MapFragment.tiltFor(130f, 80.0, MapEngine.Provider.MAPBOX.maxTilt), 1e-9)
        assertEquals(0.0, MapFragment.tiltFor(0f, 0.0), 1e-9)
    }

    @Test
    fun theArrowSitsLowOnTheScreen() {
        // The camera's focus is the middle of the area below the top padding.
        val h = 2000
        val pad = MapFragment.topPaddingFor(h)
        assertEquals(MapFragment.ARROW_HEIGHT * h, (pad + h) / 2, 1e-6)
    }

    @Test
    fun parkedGpsWanderLeavesTheMapStill() {
        // Stopped, a few metres of wander: not drawn (with or without a speed in the fix).
        assertTrue(MapFragment.parkedJitter(0f, 3f))
        assertTrue(MapFragment.parkedJitter(null, 4.9f))
        assertTrue(MapFragment.parkedJitter(0.8f, 0f))
        // Driving, crawling or a real move: drawn.
        assertFalse(MapFragment.parkedJitter(1.0f, 1f))
        assertFalse(MapFragment.parkedJitter(15f, 3f))
        assertFalse(MapFragment.parkedJitter(0f, 5f))
        assertFalse(MapFragment.parkedJitter(null, 12f))
        // The first fix (nothing drawn yet) is always drawn.
        assertFalse(MapFragment.parkedJitter(0f, null))
    }
}
