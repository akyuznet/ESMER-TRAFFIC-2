package com.rfsentinel.app.alpr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BundledCamerasTest {

    @Test
    fun parsesEsmerTrafficLines() {
        val cams = BundledCameras.parse(sequenceOf(
            "# a comment",
            "C,-33.89018,151.12799,fixed school,60,90,nsw",
            "C,-33.80000,151.00000,redlight,,,osm",
            "C,-33.70000,151.10000,average,110,,osm",
            "not a camera",
            "C,abc,151.0,fixed,,,osm",
        ))
        assertEquals(3, cams.size)
        val fixed = cams[0]
        assertEquals(KnownCamera.Kind.SPEED, fixed.type)
        assertEquals(60, fixed.maxspeed)
        assertEquals(90, fixed.direction)
        assertEquals("Transport for NSW", fixed.operator)
        assertEquals("esmer/nsw/-33.89018,151.12799", fixed.osmId)
        assertTrue(BundledCameras.isBundled(fixed))
        assertTrue(BundledCameras.fromNsw(fixed))
        val red = cams[1]
        assertEquals(KnownCamera.Kind.RED_LIGHT, red.type)
        assertNull(red.maxspeed)
        assertNull(red.direction)
        assertNull(red.operator)
        assertEquals(KnownCamera.Kind.SPEED, cams[2].type)
        assertEquals(110, cams[2].maxspeed)
    }

    @Test
    fun skipsCamerasTheDownloadAlreadyHas() {
        val bundled = BundledCameras.parse(sequenceOf(
            "C,-33.80000,151.00000,fixed,,,nsw",   // OSM has it 50 m away
            "C,-33.81000,151.00000,redlight,,,nsw", // OSM has a speed camera here, not a red-light one
            "C,-33.90000,151.20000,fixed,,,osm",   // nothing near
        ))
        val cached = listOf(
            KnownCamera("node/1", -33.80045, 151.0, null, null, null, KnownCamera.Kind.SPEED),
            KnownCamera("node/2", -33.81, 151.0, null, null, null, KnownCamera.Kind.SPEED),
            KnownCamera("node/3", -33.9, 151.2, null, null, null, KnownCamera.Kind.ALPR),
        )
        val kept = BundledCameras.notIn(cached, bundled)
        assertEquals(listOf(bundled[1], bundled[2]), kept)
        assertEquals(bundled, BundledCameras.notIn(emptyList(), bundled))
    }

    private fun asset(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name")
        .map { File(it) }.first { it.exists() }.readLines()

    @Test
    fun builtInListHasTheOfficialNswSites() {
        val nsw = BundledCameras.nsw(asset(BundledCameras.TFNSW_CAMERAS), asset(BundledCameras.TFNSW_TUNNELS))
        val cams = BundledCameras.combine(nsw, BundledCameras.parse(asset(BundledCameras.ASSET).asSequence()))
        assertTrue("expected the imported cameras, got ${cams.size}", cams.size > 1000)
        assertTrue("expected the NSW map's sites, got ${nsw.size}", nsw.size > 350)
        // Camden Valley Way / M5 at Prestons (TfNSW 7237), missing from ESMERTRAFFIC's older cameras.csv.
        assertTrue(cams.any { it.type == KnownCamera.Kind.RED_LIGHT && kotlin.math.abs(it.lat + 33.956767) < 1e-4 && kotlin.math.abs(it.lon - 150.875755) < 1e-4 })
        // Tunnel zones become one camera at the entrance, facing in.
        assertTrue(nsw.any { it.direction != null })
        assertEquals(cams.size, cams.distinctBy { it.osmId + it.type }.size)
    }

    @Test
    fun officialSiteWinsOverOsmCopy() {
        val nsw = listOf(KnownCamera("esmer/nsw/a", -33.8, 151.0, null, "Transport for NSW", null, KnownCamera.Kind.SPEED))
        val esmer = BundledCameras.parse(sequenceOf(
            "C,-33.80050,151.00000,fixed,80,45,osm", // the same camera, 55 m off: lends its limit and facing
            "C,-33.90000,151.00000,fixed,,,osm",     // elsewhere: kept
            "C,-33.95000,151.00000,fixed,,,nsw",     // old NSW copy: left out
        ))
        val out = BundledCameras.combine(nsw, esmer)
        assertEquals(2, out.size)
        assertEquals(80, out[0].maxspeed)
        assertEquals(45, out[0].direction)
        assertEquals("esmer/nsw/a", out[0].osmId)
        assertEquals(-33.9, out[1].lat, 1e-9)
    }

    @Test
    fun csvQuotedCommas() {
        assertEquals(listOf("a, b", "c", "say \"hi\""), BundledCameras.csvFields("\"a, b\",c,\"say \"\"hi\"\"\""))
    }
}
