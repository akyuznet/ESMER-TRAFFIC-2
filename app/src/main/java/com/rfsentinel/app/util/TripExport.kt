package com.rfsentinel.app.util

import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.rfsentinel.app.data.TripEntity
import com.rfsentinel.app.data.TripPointEntity
import com.rfsentinel.app.util.ExportText.iso
import java.util.Locale

/** Exports a recorded trace: your GPS track. Pure Kotlin, unit-tested. */
object TripExport {

    private fun x(s: String?): String = ExportText.xml(s)

    /** GPX 1.1: one track segment. */
    fun gpx(trip: TripEntity, points: List<TripPointEntity>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"ESMER TRAFFIC\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        sb.append("  <metadata><name>").append(x(trip.name)).append("</name><time>").append(iso(trip.startTime)).append("</time></metadata>\n")
        sb.append("  <trk><name>").append(x(trip.name)).append("</name><trkseg>\n")
        points.forEach { p ->
            sb.append(String.format(Locale.US, "    <trkpt lat=\"%.7f\" lon=\"%.7f\"><time>%s</time></trkpt>\n", p.lat, p.lon, iso(p.time)))
        }
        sb.append("  </trkseg></trk>\n</gpx>\n")
        return sb.toString()
    }

    /** KML: the trace as a line. */
    fun kml(trip: TripEntity, points: List<TripPointEntity>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        sb.append("  <name>").append(x(trip.name)).append("</name>\n")
        sb.append("  <Style id=\"trace\"><LineStyle><color>ff2d62e0</color><width>4</width></LineStyle></Style>\n")
        if (points.size >= 2) {
            sb.append("  <Placemark><name>Trace</name><styleUrl>#trace</styleUrl><LineString><tessellate>1</tessellate><coordinates>\n")
            points.forEach { p -> sb.append(String.format(Locale.US, "    %.7f,%.7f,0\n", p.lon, p.lat)) }
            sb.append("  </coordinates></LineString></Placemark>\n")
        }
        sb.append("</Document>\n</kml>\n")
        return sb.toString()
    }

    /** GeoJSON FeatureCollection (RFC 7946): the trace as a LineString. */
    fun geoJson(trip: TripEntity, points: List<TripPointEntity>): String {
        val features = JsonArray()
        if (points.isNotEmpty()) {
            features.add(JsonObject().apply {
                addProperty("type", "Feature")
                add("geometry", JsonObject().apply {
                    addProperty("type", "LineString")
                    add("coordinates", JsonArray().apply {
                        points.forEach { p -> add(JsonArray().apply { add(p.lon); add(p.lat) }) }
                    })
                })
                add("properties", JsonObject().apply {
                    addProperty("kind", "trace"); addProperty("name", trip.name)
                    addProperty("start", iso(trip.startTime)); trip.endTime?.let { addProperty("end", iso(it)) }
                    addProperty("distanceM", Math.round(trip.distanceM))
                    add("times", JsonArray().apply { points.forEach { add(iso(it.time)) } })
                })
            })
        }
        val root = JsonObject().apply {
            addProperty("type", "FeatureCollection")
            add("features", features)
        }
        return GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(root)
    }
}
