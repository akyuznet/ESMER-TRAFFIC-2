package com.rfsentinel.app.alpr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class BundledCamerasTest {

    private fun cam(id: String, lat: Double, lon: Double, kind: KnownCamera.Kind = KnownCamera.Kind.SPEED, speed: Int? = null, dir: Int? = null) =
        KnownCamera(id, lat, lon, null, null, dir, kind, speed)

    @Test
    fun skipsCamerasTheDownloadAlreadyHas() {
        val bundled = listOf(
            cam("esmer/osm/a", -33.80000, 151.0),                          // the download has it 50 m away
            cam("esmer/osm/b", -33.81000, 151.0, KnownCamera.Kind.RED_LIGHT), // the download has a speed camera here, not a red-light one
            cam("esmer/osm/c", -33.90000, 151.2),                          // nothing near
        )
        val cached = listOf(
            cam("node/1", -33.80045, 151.0),
            cam("node/2", -33.81, 151.0),
            cam("node/3", -33.9, 151.2, KnownCamera.Kind.ALPR),
        )
        val kept = BundledCameras.notIn(cached, bundled)
        assertEquals(listOf(bundled[1], bundled[2]), kept)
        assertEquals(bundled, BundledCameras.notIn(emptyList(), bundled))
    }

    @Test
    fun withTheDownloadAnOfficialSiteWinsAndTakesItsLimitAndFacing() {
        val official = cam("esmer/nsw/a", -33.8, 151.0)
        val osmBuiltIn = cam("esmer/osm/b", -33.9, 151.0)
        val cached = listOf(
            cam("node/1", -33.80040, 151.0, speed = 60, dir = 90), // the same camera as the official site
            cam("node/2", -33.90030, 151.0, speed = 80),           // the same as the built-in OSM one: the download's copy stays
            cam("node/3", -34.0, 151.0),                           // only in the download
        )
        val out = BundledCameras.withCache(cached, listOf(official, osmBuiltIn))
        assertEquals(setOf("node/2", "node/3", "esmer/nsw/a"), out.map { it.osmId }.toSet())
        val site = out.first { it.osmId == "esmer/nsw/a" }
        assertEquals(-33.8, site.lat, 1e-9)
        assertEquals(60, site.maxspeed)
        assertEquals(90, site.direction)
        // Nothing downloaded: the built-in list as it is.
        assertEquals(listOf(official, osmBuiltIn), BundledCameras.withCache(emptyList(), listOf(official, osmBuiltIn)))
    }

    @Test
    fun anOfficialSiteKeepsItsOwnFacing() {
        val official = cam("esmer/act/a", -35.3, 149.1, dir = 0)
        val out = BundledCameras.withCache(listOf(cam("node/1", -35.3003, 149.1, dir = 180)), listOf(official))
        assertEquals(listOf(official), out)
    }

    private fun assetFile(name: String) = listOf("src/main/assets/$name", "app/src/main/assets/$name")
        .map { File(it) }.first { it.exists() }

    @Test
    fun builtInListCoversAustralia() {
        val nsw = BundledCameras.nsw(assetFile(BundledCameras.TFNSW_CAMERAS).readLines(), assetFile(BundledCameras.TFNSW_TUNNELS).readLines())
        val act = assetFile(AustraliaCameras.ACT_ASSET).bufferedReader().use { AustraliaCameras.act(it) }
        val osm = assetFile(AustraliaCameras.OSM_ASSET).bufferedReader().use { AustraliaCameras.osm(it) }
        val cams = BundledCameras.combine(nsw + act, osm)
        assertTrue("expected the NSW map's sites, got ${nsw.size}", nsw.size > 350)
        assertTrue("expected the ACT's fixed cameras, got ${act.size}", act.size >= 20)
        assertTrue("expected OpenStreetMap's Australian cameras, got ${osm.size}", osm.size > 1000)
        // Camden Valley Way / M5 at Prestons (TfNSW 7237).
        assertTrue(cams.any { it.type == KnownCamera.Kind.RED_LIGHT && kotlin.math.abs(it.lat + 33.956767) < 1e-4 && kotlin.math.abs(it.lon - 150.875755) < 1e-4 })
        // Tunnel zones become one camera at the entrance, facing in.
        assertTrue(nsw.any { it.direction != null })
        // Every state and territory has cameras.
        fun count(latMin: Double, latMax: Double, lonMin: Double, lonMax: Double) =
            cams.count { it.lat in latMin..latMax && it.lon in lonMin..lonMax }
        assertTrue("WA", count(-36.0, -13.0, 112.5, 129.0) > 30)
        assertTrue("SA", count(-38.5, -26.0, 129.0, 141.0) > 30)
        assertTrue("VIC (Melbourne)", count(-38.5, -37.5, 144.5, 145.6) > 50)
        assertTrue("QLD (Brisbane, Gold Coast)", count(-28.2, -27.0, 152.5, 153.6) > 20)
        assertTrue("TAS", count(-44.0, -39.5, 143.5, 149.0) > 3)
        assertTrue("NT (Darwin)", count(-12.8, -12.2, 130.7, 131.2) > 5)
        assertEquals(cams.size, cams.distinctBy { it.osmId + it.type }.size)
        assertTrue(cams.all { BundledCameras.isBundled(it) })
    }

    @Test
    fun officialSiteWinsOverOsmCopy() {
        val nsw = listOf(KnownCamera("esmer/nsw/a", -33.8, 151.0, null, "Transport for NSW", null, KnownCamera.Kind.SPEED))
        val osm = listOf(
            cam("esmer/osm/x", -33.80050, 151.0, speed = 80, dir = 45), // the same camera, 55 m off: lends its limit and facing
            cam("esmer/osm/y", -33.90000, 151.0),                       // elsewhere: kept
        )
        val out = BundledCameras.combine(nsw, osm)
        assertEquals(2, out.size)
        assertEquals(80, out[0].maxspeed)
        assertEquals(45, out[0].direction)
        assertEquals("esmer/nsw/a", out[0].osmId)
        assertEquals(-33.9, out[1].lat, 1e-9)
    }

    @Test
    fun sourcesAreNamed() {
        assertTrue(BundledCameras.source(cam("esmer/nsw/a", 0.0, 0.0)).contains("Transport for NSW"))
        assertTrue(BundledCameras.source(cam("esmer/act/a", 0.0, 0.0)).contains("ACT Government"))
        assertTrue(BundledCameras.source(cam("esmer/osm/a", 0.0, 0.0)).contains("OpenStreetMap"))
        assertTrue(BundledCameras.isOfficial(cam("esmer/act/a", 0.0, 0.0)))
        assertFalse(BundledCameras.isOfficial(cam("esmer/osm/a", 0.0, 0.0)))
        assertNull(cam("x", 0.0, 0.0).maxspeed)
    }

    @Test
    fun csvQuotedCommas() {
        assertEquals(listOf("a, b", "c", "say \"hi\""), BundledCameras.csvFields("\"a, b\",c,\"say \"\"hi\"\"\""))
    }
}
