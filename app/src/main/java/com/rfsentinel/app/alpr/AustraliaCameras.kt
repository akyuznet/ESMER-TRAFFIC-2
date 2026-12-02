package com.rfsentinel.app.alpr

import com.google.gson.JsonParser
import com.rfsentinel.app.service.DeviceRegistry
import java.io.Reader
import java.util.Locale

/**
 * The parts of the built-in Australian camera list that aren't NSW's ([BundledCameras.nsw]):
 *
 *  - **ACT**: the ACT Government's traffic camera locations (data.act.gov.au, CC BY 4.0) - its fixed speed,
 *    red-light-and-speed and point-to-point cameras. Mobile camera sites (over a thousand, most empty on any day)
 *    and decommissioned cameras are left out.
 *  - **OpenStreetMap**: every fixed, red-light and average-speed camera mapped in Australia (ODbL), for the
 *    states that publish no camera positions as data. Classified as ESMERTRAFFIC does: a `highway=speed_camera`
 *    node, the device of an enforcement relation, a red-light camera tagged on the signals, or a surveillance
 *    camera recorded as a red-light one.
 *
 * Both are built into the app as the services return them ([ACT_ASSET], [OSM_ASSET]) and refreshed monthly
 * ([CameraUpdate]) into files of the same form, so one parser reads either.
 */
object AustraliaCameras {

    const val ACT_ASSET = "cameras/act_cameras.json"
    const val OSM_ASSET = "cameras/osm_australia.json"

    /** The ACT's fixed cameras, as the open data API returns them. */
    const val ACT_URL = "https://www.data.act.gov.au/resource/426s-vdu4.json?\$limit=5000&\$where=camera_type%20!%3D%20%27MOBILE%20SPEED%20CAMERA%27"

    /** Australia, mainland and Tasmania, as a box: south of Papua New Guinea and Timor, west of New Zealand. */
    private const val BOX = "(-44.0,112.5,-10.4,154.0)"

    /** Every camera of ours in [BOX] (about 2,000 elements, ~600 KB; under a minute on the main server). */
    val OSM_QUERY = """
        [out:json][timeout:300];
        (
         node["highway"="speed_camera"]$BOX;
         rel["type"="enforcement"]["enforcement"~"maxspeed|traffic_signals|traffic_signal|average_speed|red_light"]$BOX;
        )->.a;
        node(r.a:"device")->.devices;
        (
         node["enforcement"~"traffic_signal|red_light"]$BOX;
         node["man_made"="surveillance"]["surveillance"~"red_light"]$BOX;
         node["man_made"="surveillance"]["description"~"red.?light",i]$BOX;
        )->.b;
        (.a; .devices; .b;);
        out body qt;
    """.trimIndent()

    fun fromAct(c: KnownCamera) = c.osmId.startsWith(BundledCameras.ID_PREFIX + "act/")

    // ---- ACT ------------------------------------------------------------------------------------

    /** The ACT's current fixed, red-light and point-to-point cameras; empty when [json] isn't the API's list. */
    fun act(json: Reader, today: String = java.time.LocalDate.now().toString()): List<KnownCamera> {
        val rows = runCatching { JsonParser.parseReader(json).asJsonArray }.getOrNull() ?: return emptyList()
        val out = ArrayList<KnownCamera>()
        for (el in rows) {
            val o = runCatching { el.asJsonObject }.getOrNull() ?: continue
            fun s(key: String) = o.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim().orEmpty()
            val type = s("camera_type").uppercase(Locale.ROOT)
            val kind = when {
                type.contains("MOBILE") -> continue
                type.contains("RED LIGHT") -> KnownCamera.Kind.RED_LIGHT
                type.contains("SPEED") || type.contains("POINT TO POINT") -> KnownCamera.Kind.SPEED
                else -> continue
            }
            // Gone already (an ISO date or timestamp, compared as text): not a camera to warn of.
            val gone = s("decommissioned_camera_date")
            if (gone.isNotEmpty() && gone.take(10) <= today) continue
            val lat = s("latitude").toDoubleOrNull() ?: continue
            val lon = s("longitude").toDoubleOrNull() ?: continue
            if (lat !in -36.0..-35.0 || lon !in 148.7..149.5) continue // the ACT and a margin
            val code = s("camera_location_code")
            out += KnownCamera(
                osmId = BundledCameras.ID_PREFIX + "act/" + String.format(Locale.ROOT, "%.5f,%.5f", lat, lon),
                lat = lat, lon = lon, brand = null, operator = "ACT Government",
                direction = travelDirection(s("location_description"), code),
                kind = kind
            )
        }
        return out.distinctBy { it.osmId + it.type }
    }

    /** The way the traffic it checks drives: from "NORTHBOUND" in the description or an N / S code (1026N). */
    internal fun travelDirection(description: String, code: String): Int? {
        val d = description.uppercase(Locale.ROOT)
        return when {
            "NORTHBOUND" in d -> 0
            "EASTBOUND" in d -> 90
            "SOUTHBOUND" in d -> 180
            "WESTBOUND" in d -> 270
            code.endsWith("N", ignoreCase = true) -> 0
            code.endsWith("S", ignoreCase = true) -> 180
            else -> null
        }
    }

    // ---- OpenStreetMap --------------------------------------------------------------------------

    private class Node(val lat: Double, val lon: Double, val tags: Map<String, String>)

    /**
     * The cameras in an Overpass answer to [OSM_QUERY]. Throws when Overpass says it gave up part-way (it still
     * answers 200 with what it had): a partial list would silently drop cameras.
     */
    fun osm(json: Reader): List<KnownCamera> {
        val root = JsonParser.parseReader(json).asJsonObject
        root.get("remark")?.asString?.let { if (it.contains("error", ignoreCase = true)) throw java.io.IOException("Overpass: $it") }
        val nodes = HashMap<Long, Node>()
        val devices = HashMap<Long, String>()
        for (el in root.getAsJsonArray("elements") ?: return emptyList()) {
            val o = el.asJsonObject
            val id = o.get("id")?.asLong ?: continue
            val tags = o.getAsJsonObject("tags")?.entrySet()
                ?.filter { it.value.isJsonPrimitive }?.associate { it.key to it.value.asString }.orEmpty()
            when (o.get("type")?.asString) {
                "node" -> {
                    val lat = o.get("lat")?.asDouble ?: continue
                    val lon = o.get("lon")?.asDouble ?: continue
                    nodes[id] = Node(lat, lon, tags)
                }
                "relation" -> {
                    val enforcement = tags["enforcement"] ?: continue
                    // A device in several relations - a red-light camera that also checks speed - keeps both kinds.
                    o.getAsJsonArray("members")?.forEach { m ->
                        val mo = m.asJsonObject
                        if (mo.get("type")?.asString == "node" && mo.get("role")?.asString == "device") {
                            devices.merge(mo.get("ref").asLong, enforcement) { a, b -> "$a;$b" }
                        }
                    }
                }
            }
        }
        val out = ArrayList<KnownCamera>()
        for ((id, n) in nodes) {
            val kind = classify(n.tags, devices[id]) ?: continue
            out += KnownCamera(
                osmId = BundledCameras.ID_PREFIX + "osm/" + String.format(Locale.ROOT, "%.5f,%.5f", n.lat, n.lon),
                lat = n.lat, lon = n.lon, brand = null, operator = null,
                direction = KnownCameras.parseDirection(n.tags["direction"] ?: n.tags["camera:direction"]),
                kind = kind,
                maxspeed = if (kind == KnownCamera.Kind.SPEED) KnownCameras.parseMaxspeed(n.tags["maxspeed"])?.takeIf { it in 5..130 } else null
            )
        }
        return dedupe(out)
    }

    private val RED_LIGHT_TEXT = Regex("""red.?light""")

    /** A node's kind, or null when it isn't an enforcement camera ([relationEnforcement]: of a relation it is the device of). */
    internal fun classify(tags: Map<String, String>, relationEnforcement: String?): KnownCamera.Kind? {
        val surveillance = tags["surveillance"].orEmpty().lowercase(Locale.ROOT)
        val described = tags["description"].orEmpty().lowercase(Locale.ROOT)
        val mapped = when {
            tags["highway"] == "speed_camera" || relationEnforcement != null -> true
            tags["enforcement"] != null -> true
            tags["man_made"] == "surveillance" -> "red_light" in surveillance || RED_LIGHT_TEXT.containsMatchIn(described)
            else -> false
        }
        if (!mapped) return null
        // Found only by a tag on the signals or a surveillance camera, a node a mapper flagged as doubtful
        // ("unsure if there are enforcement cameras here") is not worth a warning.
        if (tags["highway"] != "speed_camera" && relationEnforcement == null && tags["fixme"] != null) return null
        val hint = listOfNotNull(relationEnforcement, tags["enforcement"], tags["speed_camera"], tags["camera:type"], surveillance, described)
            .joinToString(";").lowercase(Locale.ROOT)
        return when {
            "average" in hint -> KnownCamera.Kind.SPEED
            "traffic_signal" in hint || "red_light" in hint || RED_LIGHT_TEXT.containsMatchIn(hint) -> KnownCamera.Kind.RED_LIGHT
            else -> KnownCamera.Kind.SPEED
        }
    }

    /**
     * Drops a camera mapped twice - as a camera node and again as an enforcement relation's device, or two nodes
     * a few metres apart - keeping whichever says more. Two facing clearly different ways are both kept.
     */
    internal fun dedupe(cameras: List<KnownCamera>): List<KnownCamera> {
        fun detail(c: KnownCamera) = (if (c.type == KnownCamera.Kind.RED_LIGHT) 4 else 0) +
            (if (c.maxspeed != null) 2 else 0) + (if (c.direction != null) 1 else 0)
        val out = ArrayList<KnownCamera>(cameras.size)
        val cells = HashMap<Long, MutableList<KnownCamera>>()
        fun key(la: Int, lo: Int) = la.toLong() * 100_000L + lo
        for (c in cameras.sortedByDescending(::detail)) {
            val la = kotlin.math.floor(c.lat * 1000).toInt()
            val lo = kotlin.math.floor(c.lon * 1000).toInt()
            var twin = false
            for (i in -1..1) for (j in -1..1) {
                twin = twin || cells[key(la + i, lo + j)]?.any { k ->
                    DeviceRegistry.metersBetween(k.lat, k.lon, c.lat, c.lon) <= DUPLICATE_M &&
                        (k.direction == null || c.direction == null || angle(k.direction, c.direction) <= 60)
                } == true
            }
            if (twin) continue
            out += c
            cells.getOrPut(key(la, lo)) { ArrayList() } += c
        }
        return out
    }

    /** Two OSM cameras this close that agree on direction are one camera mapped twice. */
    private const val DUPLICATE_M = 30.0

    private fun angle(a: Int, b: Int): Int = kotlin.math.abs(((a - b) % 360 + 540) % 360 - 180)
}
