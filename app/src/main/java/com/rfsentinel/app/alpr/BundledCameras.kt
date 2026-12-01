package com.rfsentinel.app.alpr

import android.content.Context
import com.rfsentinel.app.service.DeviceRegistry
import java.util.Locale
import kotlin.math.floor

/**
 * Speed and red-light cameras imported from the ESMERTRAFFIC project: every fixed, red-light and tunnel camera on
 * Transport for NSW's speed camera map ([TFNSW_CAMERAS], [TFNSW_TUNNELS]) plus OpenStreetMap's fixed, red-light
 * and average-speed cameras across Australia (the `osm` lines of [ASSET]). As in ESMERTRAFFIC, the NSW sites are
 * the authority: an OSM camera within [SAME_CAMERA_M] of one is the same camera, and only lends it its limit and
 * facing ([combine]).
 *
 * Built into the app, so they warn offline from the first launch, and kept apart from [AlprStore]'s download
 * cache, so an area refresh (which replaces every cached camera in its box) never drops them. Where the cache
 * has a camera of the same kind within [SAME_CAMERA_M], that one is shown instead ([notIn]).
 *
 * Lines are ESMERTRAFFIC's `C,lat,lon,type,limit,bearing,source`: type `fixed`, `redlight` or `average`
 * (with ` school` for a school zone), limit and bearing may be blank, source `nsw` or `osm`.
 *
 * Data © OpenStreetMap contributors (ODbL); Transport for NSW (CC BY 4.0).
 */
object BundledCameras {

    const val ASSET = "esmer_cameras.csv"
    /** Transport for NSW's speed camera map (ESMERTRAFFIC's CameraSources says how to refresh it). */
    const val TFNSW_CAMERAS = "tfnsw/speed_cameras_data.csv"
    /** The two ends of each tunnel zone: `objectPublicID:startLat,startLon,nearStartLat,nearStartLon,endLat,endLon,nearEndLat,nearEndLon`. */
    const val TFNSW_TUNNELS = "tfnsw/speed_camera_tunnels.txt"
    const val ID_PREFIX = "esmer/"

    /** Two cameras of one kind this close are the same camera. */
    const val SAME_CAMERA_M = 150.0

    fun isBundled(c: KnownCamera) = c.osmId.startsWith(ID_PREFIX)

    fun fromNsw(c: KnownCamera) = c.osmId.startsWith(ID_PREFIX + "nsw/")

    /** Where a bundled camera's data comes from, for alerts and the camera's details. */
    fun source(c: KnownCamera) =
        if (fromNsw(c)) "Transport for NSW speed camera map (CC BY 4.0)" else "OpenStreetMap contributors (ODbL)"

    /** The cameras in the app's built-in list; empty when it can't be read. */
    fun read(context: Context): List<KnownCamera> {
        fun lines(name: String) = runCatching { context.assets.open(name).bufferedReader().use { it.readLines() } }
            .onFailure { android.util.Log.w("BundledCameras", "could not read $name", it) }
            .getOrDefault(emptyList())
        return combine(nsw(lines(TFNSW_CAMERAS), lines(TFNSW_TUNNELS)), parse(lines(ASSET).asSequence()))
    }

    /**
     * The official NSW sites plus the OSM cameras of [esmer] (its own `nsw` lines are an older copy of the NSW
     * map, so they're left out). Each NSW site takes the limit and facing of the nearest OSM camera within
     * [SAME_CAMERA_M]; OSM cameras that close to a NSW site are the same camera and are dropped.
     */
    fun combine(nsw: List<KnownCamera>, esmer: List<KnownCamera>): List<KnownCamera> {
        val osm = esmer.filterNot(::fromNsw)
        fun metres(a: KnownCamera, b: KnownCamera) = DeviceRegistry.metersBetween(a.lat, a.lon, b.lat, b.lon)
        fun close(a: KnownCamera, b: KnownCamera) =
            kotlin.math.abs(a.lat - b.lat) < 0.002 && kotlin.math.abs(a.lon - b.lon) < 0.003 && metres(a, b) <= SAME_CAMERA_M
        val sites = nsw.map { site ->
            val o = osm.filter { close(site, it) }.minByOrNull { metres(site, it) } ?: return@map site
            site.copy(
                direction = site.direction ?: o.direction,
                maxspeed = if (site.type == KnownCamera.Kind.SPEED) site.maxspeed ?: o.maxspeed else null
            )
        }
        return sites + osm.filter { o -> nsw.none { close(it, o) } }
    }

    /**
     * Transport for NSW's speed camera map ([TFNSW_CAMERAS]): fixed and red-light sites, a camera listed once per
     * approach kept once. A tunnel's cameras are inside it, where GPS drops out, so each tunnel zone becomes one
     * camera at its entrance, facing the way it's driven ([tunnelLines]). Mobile cameras are skipped.
     */
    fun nsw(cameraCsv: List<String>, tunnelLines: List<String>): List<KnownCamera> {
        val bom = 0xFEFF.toChar().toString()
        val head = csvFields(cameraCsv.firstOrNull() ?: return emptyList()).map { it.removePrefix(bom).trim() }
        fun col(name: String) = head.indexOf(name)
        val iId = col("objectPublicID")
        val iType = col("speedCameraType")
        val iTunnel = col("tunnel")
        val iRoad = col("speedCameraRoadName")
        val iLat = col("objectLocation:geoLocation:latitude")
        val iLon = col("objectLocation:geoLocation:longitude")
        if (listOf(iId, iType, iLat, iLon).any { it < 0 }) return emptyList()

        val tunnelEnds = HashMap<String, DoubleArray>()
        for (line in tunnelLines) {
            if (line.isBlank() || line.startsWith("#")) continue
            val v = line.substringAfter(':').split(',').mapNotNull { it.trim().toDoubleOrNull() }
            if (v.size == 8) tunnelEnds[line.substringBefore(':').trim()] = v.toDoubleArray()
        }

        val out = ArrayList<KnownCamera>()
        val seen = HashSet<String>()
        for (line in cameraCsv.drop(1)) {
            if (line.isBlank()) continue
            val f = csvFields(line)
            val type = f.getOrNull(iType).orEmpty()
            if (type.contains("mobile", ignoreCase = true)) continue
            val kind = when {
                type.contains("red", ignoreCase = true) -> KnownCamera.Kind.RED_LIGHT
                type.contains("speed", ignoreCase = true) || type.contains("average", ignoreCase = true) ||
                    type.contains("point", ignoreCase = true) -> KnownCamera.Kind.SPEED
                else -> continue
            }
            val lat: Double
            val lon: Double
            var facing: Int? = null
            if (f.getOrNull(iTunnel).equals("TRUE", ignoreCase = true)) {
                val e = tunnelEnds[f.getOrNull(iId)?.trim()] ?: continue
                val entrance = tunnelEntrance(e, f.getOrNull(iRoad).orEmpty())
                lat = entrance[0]; lon = entrance[1]; facing = entrance[2].toInt()
            } else {
                lat = f.getOrNull(iLat)?.trim()?.toDoubleOrNull() ?: continue
                lon = f.getOrNull(iLon)?.trim()?.toDoubleOrNull() ?: continue
            }
            if (lat !in -38.0..-27.5 || lon !in 140.5..154.5) continue // NSW and a margin
            val id = ID_PREFIX + "nsw/" + String.format(Locale.ROOT, "%.5f,%.5f", lat, lon)
            if (!seen.add(id + kind)) continue
            out += KnownCamera(id, lat, lon, null, "Transport for NSW", facing, kind)
        }
        return out
    }

    /** [lat, lon, facing] of the end of a tunnel zone a car drives in at. */
    private fun tunnelEntrance(e: DoubleArray, road: String): DoubleArray {
        val along = KnownCameras.bearingTo(e[0], e[1], e[4], e[5])
        val named = when {
            road.contains("northbound", ignoreCase = true) -> 0.0
            road.contains("eastbound", ignoreCase = true) -> 90.0
            road.contains("southbound", ignoreCase = true) -> 180.0
            road.contains("westbound", ignoreCase = true) -> 270.0
            else -> along
        }
        val diff = kotlin.math.abs(((along - named) % 360 + 540) % 360 - 180)
        return if (diff <= 90.0) doubleArrayOf(e[0], e[1], KnownCameras.bearingTo(e[0], e[1], e[2], e[3]))
        else doubleArrayOf(e[4], e[5], KnownCameras.bearingTo(e[4], e[5], e[6], e[7]))
    }

    /** One CSV line's fields: commas inside double quotes don't split, a doubled quote is a quote. */
    fun csvFields(line: String): List<String> {
        val out = ArrayList<String>()
        val cur = StringBuilder()
        var quoted = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            when {
                ch == '"' && quoted && i + 1 < line.length && line[i + 1] == '"' -> { cur.append('"'); i++ }
                ch == '"' -> quoted = !quoted
                ch == ',' && !quoted -> { out += cur.toString(); cur.setLength(0) }
                else -> cur.append(ch)
            }
            i++
        }
        out += cur.toString().trimEnd('\r')
        return out
    }

    fun parse(lines: Sequence<String>): List<KnownCamera> = lines.mapNotNull(::parseLine).toList()

    /** One camera line, or null for a comment or a line that doesn't parse. */
    fun parseLine(line: String): KnownCamera? {
        val p = line.split(',')
        if (p.size < 3 || p[0].trim() != "C") return null
        val lat = p[1].trim().toDoubleOrNull() ?: return null
        val lon = p[2].trim().toDoubleOrNull() ?: return null
        if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
        val type = p.getOrNull(3)?.trim().orEmpty()
        val kind = if (type.substringBefore(' ') == "redlight") KnownCamera.Kind.RED_LIGHT else KnownCamera.Kind.SPEED
        val source = if (p.getOrNull(6)?.trim() == "nsw") "nsw" else "osm"
        return KnownCamera(
            osmId = ID_PREFIX + source + "/" + String.format(Locale.ROOT, "%.5f,%.5f", lat, lon),
            lat = lat, lon = lon,
            brand = null,
            operator = if (source == "nsw") "Transport for NSW" else null,
            direction = p.getOrNull(5)?.trim()?.toDoubleOrNull()?.takeIf { it >= 0 }?.let { ((it % 360 + 360) % 360).toInt() },
            kind = kind,
            maxspeed = if (kind == KnownCamera.Kind.SPEED) p.getOrNull(4)?.trim()?.toIntOrNull()?.takeIf { it > 0 } else null
        )
    }

    /** The [bundled] cameras that [cached] doesn't already have (same kind within [SAME_CAMERA_M]). */
    fun notIn(cached: List<KnownCamera>, bundled: List<KnownCamera>): List<KnownCamera> {
        if (bundled.isEmpty()) return bundled
        // Grid of ~1 km cells (0.01°): each bundled camera is checked against its own and the 8 cells around it.
        fun cell(v: Double) = floor(v * 100).toInt()
        fun key(la: Int, lo: Int) = la.toLong() * 100_000L + lo
        val cells = HashMap<Long, MutableList<KnownCamera>>()
        for (c in cached) {
            if (c.type == KnownCamera.Kind.ALPR) continue
            cells.getOrPut(key(cell(c.lat), cell(c.lon))) { ArrayList() } += c
        }
        if (cells.isEmpty()) return bundled
        return bundled.filter { b ->
            val la = cell(b.lat)
            val lo = cell(b.lon)
            for (i in -1..1) for (j in -1..1) {
                val twin = cells[key(la + i, lo + j)]?.any {
                    it.type == b.type && DeviceRegistry.metersBetween(it.lat, it.lon, b.lat, b.lon) < SAME_CAMERA_M
                } == true
                if (twin) return@filter false
            }
            true
        }
    }
}
