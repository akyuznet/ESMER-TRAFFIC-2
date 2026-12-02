package com.rfsentinel.app.alpr

import android.content.Context
import com.rfsentinel.app.service.DeviceRegistry
import java.util.Locale
import kotlin.math.floor

/**
 * The speed and red-light cameras built into the app, for all of Australia:
 *
 *  - **NSW**: every fixed, red-light and tunnel camera on Transport for NSW's speed camera map ([TFNSW_CAMERAS],
 *    [TFNSW_TUNNELS]; CC BY 4.0).
 *  - **ACT**: the ACT Government's fixed, red-light and point-to-point cameras ([AustraliaCameras.act]; CC BY 4.0).
 *  - **Everywhere else** (and anything the official lists lack): OpenStreetMap's fixed, red-light and
 *    average-speed cameras across Australia ([AustraliaCameras.osm]; ODbL). The other states publish their cameras
 *    only as street addresses, if at all.
 *
 * The official sites are the authority: an OSM camera within [SAME_CAMERA_M] of one is the same camera, and only
 * lends it its limit and facing ([combine]). All three are refreshed monthly ([CameraUpdate]); until a refresh has
 * saved a copy, the one built into the app is read.
 *
 * Kept apart from [AlprStore]'s download cache, so an area refresh (which replaces every cached camera in its box)
 * never drops them; the two are combined for the map and the alerts by [withCache].
 */
object BundledCameras {

    /** Transport for NSW's speed camera map ([CameraUpdate] fetches the latest monthly). */
    const val TFNSW_CAMERAS = "tfnsw/speed_cameras_data.csv"
    /** The two ends of each tunnel zone: `objectPublicID:startLat,startLon,nearStartLat,nearStartLon,endLat,endLon,nearEndLat,nearEndLon`. */
    const val TFNSW_TUNNELS = "tfnsw/speed_camera_tunnels.txt"
    const val ID_PREFIX = "esmer/"

    /** Two cameras of one kind this close are the same camera. */
    const val SAME_CAMERA_M = 150.0

    fun isBundled(c: KnownCamera) = c.osmId.startsWith(ID_PREFIX)

    fun fromNsw(c: KnownCamera) = c.osmId.startsWith(ID_PREFIX + "nsw/")

    /** From a government list (NSW, ACT): the authority on where a camera is and what kind. */
    fun isOfficial(c: KnownCamera) = fromNsw(c) || AustraliaCameras.fromAct(c)

    /** Where a bundled camera's data comes from, for alerts and the camera's details. */
    fun source(c: KnownCamera) = when {
        fromNsw(c) -> "Transport for NSW speed camera map (CC BY 4.0)"
        AustraliaCameras.fromAct(c) -> "ACT Government traffic camera locations (CC BY 4.0)"
        else -> "OpenStreetMap contributors (ODbL)"
    }

    /** "1,684 built-in cameras: 467 NSW, 30 ACT, 1,187 OpenStreetMap · ..." (Settings). */
    @Volatile var summary = "Not loaded yet"
        private set

    /** The cameras in the app's built-in list (or its monthly refresh); empty when nothing can be read. */
    fun read(context: Context): List<KnownCamera> {
        fun <T> part(name: String, asset: String, parse: (java.io.Reader) -> List<T>): Pair<List<T>, Long> {
            val f = CameraUpdate.file(context, name)
            if (f.isFile) runCatching { f.bufferedReader().use(parse) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it to f.lastModified() }
            return runCatching { context.assets.open(asset).bufferedReader().use(parse) }
                .onFailure { android.util.Log.w("BundledCameras", "could not read $asset", it) }
                .getOrDefault(emptyList()) to 0L
        }
        val tunnels = runCatching { context.assets.open(TFNSW_TUNNELS).bufferedReader().use { it.readLines() } }.getOrDefault(emptyList())
        val (nsw, nswAt) = part(CameraUpdate.NSW_FILE, TFNSW_CAMERAS) { nsw(it.readLines(), tunnels) }
        val (act, actAt) = part(CameraUpdate.ACT_FILE, AustraliaCameras.ACT_ASSET) { AustraliaCameras.act(it) }
        val (osm, osmAt) = part(CameraUpdate.OSM_FILE, AustraliaCameras.OSM_ASSET) { AustraliaCameras.osm(it) }
        val all = combine(nsw + act, osm)
        val updated = listOf(nswAt, actAt, osmAt).filter { it > 0 }.minOrNull()
        summary = String.format(Locale.US, "%,d built-in cameras: %,d NSW, %,d ACT and %,d from OpenStreetMap (rest of Australia) · %s",
            all.size, nsw.size, act.size, all.size - nsw.size - act.size,
            if (updated == null) "as built into the app; checked for updates monthly"
            else "updated " + java.text.DateFormat.getDateInstance().format(java.util.Date(updated)) + "; checked monthly")
        return all
    }

    /**
     * The [official] sites (NSW, ACT) plus the [osm] cameras. Each official site takes the limit and facing of the
     * nearest OSM camera within [SAME_CAMERA_M]; OSM cameras that close to an official site are the same camera
     * and are dropped.
     */
    fun combine(official: List<KnownCamera>, osm: List<KnownCamera>): List<KnownCamera> {
        fun metres(a: KnownCamera, b: KnownCamera) = DeviceRegistry.metersBetween(a.lat, a.lon, b.lat, b.lon)
        fun close(a: KnownCamera, b: KnownCamera) =
            kotlin.math.abs(a.lat - b.lat) < 0.002 && kotlin.math.abs(a.lon - b.lon) < 0.003 && metres(a, b) <= SAME_CAMERA_M
        val sites = official.map { site ->
            val o = osm.filter { close(site, it) }.minByOrNull { metres(site, it) } ?: return@map site
            site.copy(
                direction = site.direction ?: o.direction,
                maxspeed = if (site.type == KnownCamera.Kind.SPEED) site.maxspeed ?: o.maxspeed else null
            )
        }
        return sites + osm.filter { o -> official.none { close(it, o) } }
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

    /**
     * What the map and the alerts use: the cameras downloaded for the areas around you ([cached]) and the built-in
     * ones, each camera once. Where both have the same camera (same kind within [SAME_CAMERA_M]), an official
     * built-in site wins and takes the download's limit and facing when it has none of its own; otherwise the
     * download's copy (the newer OpenStreetMap data) is kept.
     */
    fun withCache(cached: List<KnownCamera>, bundled: List<KnownCamera>): List<KnownCamera> {
        if (bundled.isEmpty()) return cached
        val (official, osm) = bundled.partition(::isOfficial)
        val cells = grid(cached)
        val replaced = HashSet<KnownCamera>()
        val sites = official.map { site ->
            val twins = twinsOf(site, cells)
            if (twins.isEmpty()) return@map site
            replaced += twins
            val o = twins.minBy { DeviceRegistry.metersBetween(it.lat, it.lon, site.lat, site.lon) }
            site.copy(
                direction = site.direction ?: o.direction,
                maxspeed = if (site.type == KnownCamera.Kind.SPEED) site.maxspeed ?: twins.firstNotNullOfOrNull { it.maxspeed } else null
            )
        }
        val kept = if (replaced.isEmpty()) cached else cached.filterNot { it in replaced }
        return kept + sites + notIn(kept, osm)
    }

    private fun cell(v: Double) = floor(v * 100).toInt()
    private fun key(la: Int, lo: Int) = la.toLong() * 100_000L + lo

    /** Speed and red-light cameras by ~1 km cell (0.01°). */
    private fun grid(cameras: List<KnownCamera>): HashMap<Long, MutableList<KnownCamera>> {
        val cells = HashMap<Long, MutableList<KnownCamera>>()
        for (c in cameras) {
            if (c.type == KnownCamera.Kind.ALPR) continue
            cells.getOrPut(key(cell(c.lat), cell(c.lon))) { ArrayList() } += c
        }
        return cells
    }

    /** The cameras in [cells] of [b]'s kind within [SAME_CAMERA_M] of it (its own and the 8 cells around). */
    private fun twinsOf(b: KnownCamera, cells: Map<Long, List<KnownCamera>>): List<KnownCamera> {
        val la = cell(b.lat)
        val lo = cell(b.lon)
        val out = ArrayList<KnownCamera>(0)
        for (i in -1..1) for (j in -1..1) cells[key(la + i, lo + j)]?.forEach {
            if (it.type == b.type && DeviceRegistry.metersBetween(it.lat, it.lon, b.lat, b.lon) < SAME_CAMERA_M) out += it
        }
        return out
    }

    /** The [bundled] cameras that [cached] doesn't already have (same kind within [SAME_CAMERA_M]). */
    fun notIn(cached: List<KnownCamera>, bundled: List<KnownCamera>): List<KnownCamera> {
        if (bundled.isEmpty()) return bundled
        val cells = grid(cached)
        if (cells.isEmpty()) return bundled
        return bundled.filter { twinsOf(it, cells).isEmpty() }
    }
}
