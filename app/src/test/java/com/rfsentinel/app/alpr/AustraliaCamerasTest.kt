package com.rfsentinel.app.alpr

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.StringReader

class AustraliaCamerasTest {

    @Test
    fun actKeepsFixedRedLightAndPointToPointCameras() {
        val json = """[
          {"camera_type":"RED LIGHT AND SPEED CAMERA","camera_location_code":"1025","latitude":"-35.1863","longitude":"149.1191","location_description":"GUNGAHLIN DRIVE/GUNDAROO DRIVE"},
          {"camera_type":"FIXED ONLY SPEED CAMERA","camera_location_code":"1026N","latitude":"-35.19213","longitude":"149.08327","location_description":"BARTON HIGHWAY"},
          {"camera_type":"POINT TO POINT CAMERA","camera_location_code":"2002/2003","latitude":"-35.3471","longitude":"149.10827","location_description":"HINDMARSH DRIVE WESTBOUND BETWEEN MUGGA LANE AND TYAGARAH STREET"},
          {"camera_type":"MOBILE SPEED CAMERA","camera_location_code":"0001A","latitude":"-35.3139","longitude":"149.0995"},
          {"camera_type":"FIXED ONLY SPEED CAMERA","camera_location_code":"1099","latitude":"-35.30","longitude":"149.10","decommissioned_camera_date":"2020-01-31T00:00:00.000"},
          {"camera_type":"FIXED ONLY SPEED CAMERA","camera_location_code":"1098","latitude":"-33.0","longitude":"151.0"},
          {"latitude":"-35.3","longitude":"149.1"}
        ]"""
        val cams = AustraliaCameras.act(StringReader(json), today = "2026-12-02")
        assertEquals(3, cams.size)
        assertEquals(KnownCamera.Kind.RED_LIGHT, cams[0].type)
        assertNull(cams[0].direction)
        assertEquals(KnownCamera.Kind.SPEED, cams[1].type)
        assertEquals(0, cams[1].direction)     // 1026N: northbound
        assertEquals(270, cams[2].direction)   // westbound
        assertTrue(cams.all { AustraliaCameras.fromAct(it) && BundledCameras.isOfficial(it) })
        assertEquals("ACT Government", cams[0].operator)
    }

    @Test
    fun actDecommissionedLaterStillCounts() {
        val json = """[{"camera_type":"FIXED ONLY SPEED CAMERA","camera_location_code":"1","latitude":"-35.3","longitude":"149.1","decommissioned_camera_date":"2027-06-30T00:00:00.000"}]"""
        assertEquals(1, AustraliaCameras.act(StringReader(json), today = "2026-12-02").size)
    }

    @Test
    fun notTheActListGivesNothing() {
        assertTrue(AustraliaCameras.act(StringReader("{\"error\":true}")).isEmpty())
        assertTrue(AustraliaCameras.act(StringReader("not json")).isEmpty())
    }

    @Test
    fun aSchoolHoursLimitIsNotTheCamerasAllDay() {
        val json = """{"elements":[
          {"type":"node","id":1,"lat":-34.42705,"lon":150.86986,"tags":{"highway":"speed_camera","maxspeed":"40","note":"school hours"}},
          {"type":"node","id":2,"lat":-33.72259,"lon":151.11849,"tags":{"highway":"speed_camera","maxspeed":"60","name":"School zone speed camera"}}
        ]}"""
        assertEquals(listOf(null, 60), AustraliaCameras.osm(StringReader(json)).sortedBy { it.lat }.map { it.maxspeed })
    }

    @Test
    fun osmClassifiesAndDedupes() {
        val json = """{"elements":[
          {"type":"node","id":1,"lat":-37.80000,"lon":144.90000,"tags":{"highway":"speed_camera","maxspeed":"80","direction":"90"}},
          {"type":"node","id":2,"lat":-37.80010,"lon":144.90000,"tags":{"highway":"speed_camera"}},
          {"type":"node","id":3,"lat":-31.95000,"lon":115.86000,"tags":{"highway":"traffic_signals","enforcement":"traffic_signals"}},
          {"type":"node","id":4,"lat":-34.92000,"lon":138.60000,"tags":{}},
          {"type":"relation","id":9,"tags":{"type":"enforcement","enforcement":"average_speed"},"members":[{"type":"node","ref":4,"role":"device"}]},
          {"type":"node","id":5,"lat":-27.47000,"lon":153.02000,"tags":{"man_made":"surveillance","surveillance":"red_light"}},
          {"type":"node","id":6,"lat":-27.48000,"lon":153.02000,"tags":{"enforcement":"traffic_signals","fixme":"unsure if there are cameras"}},
          {"type":"node","id":7,"lat":-27.49000,"lon":153.02000,"tags":{"man_made":"surveillance","surveillance":"traffic"}}
        ]}"""
        val cams = AustraliaCameras.osm(StringReader(json))
        assertEquals(4, cams.size)
        val melb = cams.single { it.lat > -37.9 && it.lat < -37.7 }
        assertEquals(80, melb.maxspeed)   // the copy that says more is kept
        assertEquals(90, melb.direction)
        assertEquals(KnownCamera.Kind.RED_LIGHT, cams.single { it.lon in 115.0..116.0 }.type)
        assertEquals(KnownCamera.Kind.SPEED, cams.single { it.lon in 138.0..139.0 }.type) // average speed, via its relation
        assertEquals(KnownCamera.Kind.RED_LIGHT, cams.single { it.lat == -27.47 }.type)
        assertTrue(cams.all { BundledCameras.isBundled(it) && !BundledCameras.isOfficial(it) })
    }

    @Test(expected = java.io.IOException::class)
    fun aPartialOverpassAnswerIsAFailure() {
        AustraliaCameras.osm(StringReader("""{"remark":"runtime error: Query timed out","elements":[]}"""))
    }

    @Test
    fun twoCamerasFacingApartAreBothKept() {
        val a = KnownCamera("esmer/osm/a", -33.8, 151.0, null, null, 0, KnownCamera.Kind.SPEED)
        val b = KnownCamera("esmer/osm/b", -33.80005, 151.0, null, null, 180, KnownCamera.Kind.SPEED)
        assertEquals(2, AustraliaCameras.dedupe(listOf(a, b)).size)
    }
}
