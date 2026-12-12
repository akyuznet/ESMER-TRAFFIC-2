package com.rfsentinel.app.util

import com.google.gson.JsonParser
import com.rfsentinel.app.data.TripEntity
import com.rfsentinel.app.data.TripPointEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import javax.xml.parsers.DocumentBuilderFactory

class TripExportTest {

    private val trip = TripEntity(id = 1, name = "Drive <home> & back", startTime = 1_000_000L, endTime = 2_000_000L, distanceM = 1234.0)
    private val points = listOf(
        TripPointEntity(tripId = 1, time = 1_000_000L, lat = 10.50, lon = -20.57),
        TripPointEntity(tripId = 1, time = 1_030_000L, lat = 10.51, lon = -20.56),
        TripPointEntity(tripId = 1, time = 1_060_000L, lat = 10.52, lon = -20.55)
    )

    private fun parseXml(s: String) =
        DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }.newDocumentBuilder()
            .parse(s.byteInputStream())

    @Test
    fun gpxIsValidXmlWithTheTrack() {
        val doc = parseXml(TripExport.gpx(trip, points))
        assertEquals(3, doc.getElementsByTagName("trkpt").length)
        assertEquals(0, doc.getElementsByTagName("wpt").length)
        assertEquals("Drive <home> & back", doc.getElementsByTagName("name").item(0).textContent)
    }

    @Test
    fun kmlIsValidXmlWithTheLine() {
        val doc = parseXml(TripExport.kml(trip, points))
        assertEquals(1, doc.getElementsByTagName("LineString").length)
        assertEquals(1, doc.getElementsByTagName("Placemark").length)
        assertTrue(doc.getElementsByTagName("coordinates").item(0).textContent.contains("-20.5700000,10.5000000"))
    }

    @Test
    fun geoJsonHasLonLatOrder() {
        val root = JsonParser.parseString(TripExport.geoJson(trip, points)).asJsonObject
        assertEquals("FeatureCollection", root["type"].asString)
        val features = root["features"].asJsonArray
        assertEquals(1, features.size())
        val line = features[0].asJsonObject["geometry"].asJsonObject
        assertEquals("LineString", line["type"].asString)
        assertEquals(-20.57, line["coordinates"].asJsonArray[0].asJsonArray[0].asDouble, 1e-9) // [lon, lat]
        assertEquals("trace", features[0].asJsonObject["properties"].asJsonObject["kind"].asString)
    }
}
