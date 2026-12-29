package com.rfsentinel.app.limits

import android.content.Context
import android.util.JsonReader
import android.util.JsonToken
import java.io.File
import java.io.IOException
import java.io.InputStreamReader
import java.io.Writer
import java.net.HttpURLConnection
import java.net.URL
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.zip.ZipInputStream
import kotlin.math.cos
import kotlin.math.floor

/**
 * NSW school zones from Transport for NSW (via ESMERTRAFFIC, [ASSET]): each one an area around the road, its
 * limit, its two daily windows, and the term dates it runs on. Built into the app and refreshed from Transport for
 * NSW once a month when online ([start]). Those dates stop at the end of each school year, so the school holidays come
 * from the Department of Education's calendar ([SchoolCalendar]). Should both run out, a zone counts as running every
 * weekday: a warning in the holidays beats none in term.
 */
object SchoolZones {

    const val ASSET = "school_zones_nsw.csv"
    private const val FILE_NAME = "school_zones_nsw.csv"
    private const val TAG = "SchoolZones"
    private const val MAX_AGE_MS = 30L * 24 * 60 * 60 * 1000
    private const val RETRY_MS = 6L * 60 * 60 * 1000
    private const val PACKAGE = "https://data.nsw.gov.au/data/api/3/action/package_show?id=2-speed-zones"
    private const val USER_AGENT = "ESMER-TRAFFIC2/1.0 (Android; school zone times)"

    /** How far outside a zone's outline still counts as in it: a fix's own error. */
    private const val PAD_METRES = 10.0

    class Term(val from: LocalDate, val to: LocalDate, val days: Set<DayOfWeek>)

    class Zone(
        val limitKmh: Int,
        /** Minutes of the day, each window `from until to`. */
        val windows: List<IntRange>,
        val terms: List<Term>,
        val lats: DoubleArray,
        val lons: DoubleArray,
    ) {
        /** Its place in the loaded list: the map's and the alerts' key (-1 until loaded). */
        var id = -1
            internal set
        /** In the Western division, whose school year starts a week later ([use] works it out). */
        var western = false
            internal set
        val south = lats.min()
        val north = lats.max()
        val west = lons.min()
        val east = lons.max()

        /**
         * A school day: in a term of the official calendar or of the zone's own dates, and no weekend or public
         * holiday - or, past both calendars, any weekday.
         */
        fun schoolDay(day: LocalDate): Boolean {
            if (SchoolCalendar.weekend(day) || SchoolCalendar.publicHoliday(day)) return false
            if (terms.any { !day.isBefore(it.from) && !day.isAfter(it.to) && day.dayOfWeek in it.days }) return true
            if (SchoolCalendar.covers(day)) return SchoolCalendar.inTerm(day, western)
            return terms.all { it.to.isBefore(day) }
        }

        fun runningAt(time: LocalDateTime): Boolean {
            val minute = time.hour * 60 + time.minute
            if (windows.none { minute in it }) return false
            return schoolDay(time.toLocalDate())
        }

        /** When the window running at [time] ends, or null when it isn't running. */
        fun runsUntil(time: LocalDateTime): LocalDateTime? {
            if (!runningAt(time)) return null
            val minute = time.hour * 60 + time.minute
            val w = windows.first { minute in it }
            return time.toLocalDate().atStartOfDay().plusMinutes((w.last + 1).toLong())
        }

        /** When it next starts after [time] (within a year), or null. */
        fun nextStart(time: LocalDateTime): LocalDateTime? {
            val minute = time.hour * 60 + time.minute
            for (d in 0..370) {
                val day = time.toLocalDate().plusDays(d.toLong())
                if (!schoolDay(day)) continue
                val start = windows.map { it.first }.sorted().firstOrNull { d > 0 || it > minute } ?: continue
                return day.atStartOfDay().plusMinutes(start.toLong())
            }
            return null
        }

        /** The nearest corner of its outline to a position: where the map waves for it. */
        fun nearestPoint(lat: Double, lon: Double): Pair<Double, Double> {
            val i = lats.indices.minBy { LimitGeo.distanceMetres(lat, lon, lats[it], lons[it]) }
            return lats[i] to lons[i]
        }

        /** Inside the outline, or within [padMetres] of it. */
        fun contains(lat: Double, lon: Double, padMetres: Double = PAD_METRES): Boolean {
            val padLat = padMetres / LimitGeo.METRES_PER_DEGREE
            val padLon = padLat / cos(Math.toRadians(lat))
            if (lat < south - padLat || lat > north + padLat || lon < west - padLon || lon > east + padLon) return false
            var inside = false
            var j = lats.size - 1
            for (i in lats.indices) {
                if ((lats[i] > lat) != (lats[j] > lat) &&
                    lon < (lons[j] - lons[i]) * (lat - lats[i]) / (lats[j] - lats[i]) + lons[i]
                ) inside = !inside
                j = i
            }
            if (inside) return true
            j = lats.size - 1
            for (i in lats.indices) {
                if (LimitGeo.distanceToSegment(lat, lon, lats[j], lons[j], lats[i], lons[i]) <= padMetres) return true
                j = i
            }
            return false
        }
    }

    @Volatile private var grid: Map<Long, List<Zone>> = emptyMap()
    @Volatile private var all: List<Zone> = emptyList()
    @Volatile var loaded = false
        private set
    @Volatile var count = 0
        private set
    /** The last school day known, from the zones' own term dates or [SchoolCalendar]; null with no zones. */
    @Volatile var datesUntil: LocalDate? = null
        private set
    /** "3,421 NSW school zones, term dates to 17 Dec 2026 · built into the app" (Settings). */
    @Volatile var status = "Not loaded yet"
        private set
    @Volatile private var lastAttemptMs = 0L

    /** Reads the zones once (the monthly download if there is one, else the built-in list); slow, so call it off the main thread. */
    fun load(context: Context) {
        if (loaded) return
        synchronized(this) {
            if (loaded) return
            read(context.applicationContext)
        }
    }

    private fun read(context: Context) {
        val f = File(context.filesDir, FILE_NAME)
        val zones = runCatching {
            val reader = if (f.isFile) f.bufferedReader() else context.assets.open(ASSET).bufferedReader()
            reader.useLines { lines -> lines.mapNotNull(::parse).toList() }
        }.onFailure { android.util.Log.w(TAG, "could not read school zones", it) }.getOrDefault(emptyList())
        use(zones)
        loaded = true
        status = String.format(Locale.US, "%,d NSW school zones, term dates to %s · %s", zones.size,
            datesUntil?.format(DAY_YEAR) ?: "-",
            if (f.isFile) "updated " + java.text.DateFormat.getDateInstance().format(java.util.Date(f.lastModified())) else "built into the app")
        android.util.Log.i(TAG, status)
    }

    /**
     * Loads the zones (if not yet), then fetches Transport for NSW's latest - new term dates - when the copy is a
     * month old and there's a connection. Off the calling thread.
     */
    fun start(context: Context) {
        val app = context.applicationContext
        Thread({
            load(app)
            val f = File(app.filesDir, FILE_NAME)
            val age = if (f.isFile) System.currentTimeMillis() - f.lastModified() else Long.MAX_VALUE
            if (age > MAX_AGE_MS && System.currentTimeMillis() - lastAttemptMs > RETRY_MS && online(app)) refresh(app)
        }, "SchoolZones").apply { isDaemon = true }.start()
    }

    /** Tests: the zones to look in. */
    fun use(zones: List<Zone>) {
        markWestern(zones)
        val g = HashMap<Long, MutableList<Zone>>()
        val pad = PAD_METRES / LimitGeo.METRES_PER_DEGREE * 1.5
        zones.forEachIndexed { i, z ->
            z.id = i
            val x0 = floor((z.south - pad) / RoadLimits.TILE).toLong()
            val x1 = floor((z.north + pad) / RoadLimits.TILE).toLong()
            val y0 = floor((z.west - pad) / RoadLimits.TILE).toLong()
            val y1 = floor((z.east + pad) / RoadLimits.TILE).toLong()
            for (x in x0..x1) for (y in y0..y1) g.getOrPut(x * 100_000L + y) { ArrayList() } += z
        }
        grid = g
        all = zones
        count = zones.size
        val calendarEnd = SchoolCalendar.terms(western = false).last().to
        datesUntil = if (zones.isEmpty()) null else maxOf(calendarEnd, zones.flatMap { it.terms }.maxOfOrNull { it.to } ?: calendarEnd)
    }

    /**
     * The file doesn't name the division, but gives the Western zones (about 1 in 25) a first term a week off
     * everyone else's. Early 2026 copies had the two dates swapped, so it's the smaller group, not the later one.
     */
    private fun markWestern(zones: List<Zone>) {
        val starts = zones.map { z -> z.terms.minOfOrNull { it.from } }
        val usual = starts.filterNotNull().groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: return
        zones.forEachIndexed { i, z -> z.western = starts[i] == usual.plusDays(7) || starts[i] == usual.minusDays(7) }
    }

    private val SYDNEY = ZoneId.of("Australia/Sydney")
    private val BROKEN_HILL = ZoneId.of("Australia/Broken_Hill")

    /**
     * The clock a school zone here goes by, whatever the device's time zone is set to: Sydney's, or around Broken Hill
     * (which keeps South Australia's time) its own.
     */
    fun localTime(lat: Double, lon: Double, at: Instant = Instant.now()): LocalDateTime =
        LocalDateTime.ofInstant(at, if (lon < 141.8 && lat in -32.6..-31.0) BROKEN_HILL else SYDNEY)

    fun byId(id: Int): Zone? = all.getOrNull(id)

    /** The school-zone limit in force here and now, or null. */
    fun limitAt(lat: Double, lon: Double, time: LocalDateTime): Int? = activeAt(lat, lon, time)?.limitKmh

    /** The school zone in force here and now (the lowest limit if several), or null. */
    fun activeAt(lat: Double, lon: Double, time: LocalDateTime): Zone? =
        grid[RoadLimits.key(lat, lon)]
            ?.filter { it.contains(lat, lon) && it.runningAt(time) }
            ?.minByOrNull { it.limitKmh }

    /** The zones touching a box (the map's view); none for a box bigger than ~[MAX_TILES] tiles. */
    fun inBox(south: Double, west: Double, north: Double, east: Double): List<Zone> {
        val x0 = floor(south / RoadLimits.TILE).toLong(); val x1 = floor(north / RoadLimits.TILE).toLong()
        val y0 = floor(west / RoadLimits.TILE).toLong(); val y1 = floor(east / RoadLimits.TILE).toLong()
        if ((x1 - x0 + 1) * (y1 - y0 + 1) > MAX_TILES) return emptyList()
        val out = LinkedHashSet<Zone>()
        for (x in x0..x1) for (y in y0..y1) grid[x * 100_000L + y]?.forEach { z ->
            if (z.north >= south && z.south <= north && z.east >= west && z.west <= east) out += z
        }
        return out.toList()
    }
    private const val MAX_TILES = 64

    // ---- The timeline (a tapped zone, the alert's details) ----

    private val CLOCK_12 = DateTimeFormatter.ofPattern("h:mm a", Locale.ENGLISH)
    private val DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH)
    private val DAY_MONTH = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH)
    private val DAY_YEAR = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.ENGLISH)

    private fun clock(minute: Int): String = LocalDateTime.of(2000, 1, 1, 0, 0).plusMinutes(minute.toLong()).format(CLOCK_12).lowercase()

    /** "8:00 am - 9:30 am and 2:30 pm - 4:00 pm" */
    fun hours(z: Zone): String = z.windows.joinToString(" and ") { "${clock(it.first)} - ${clock(it.last + 1)}" }

    /** "Active now, until 9:30 am" / "Not active · next: Mon 2 Feb, 8:00 am". */
    fun now(z: Zone, time: LocalDateTime): String {
        z.runsUntil(time)?.let { return "Active now, until ${it.format(CLOCK_12).lowercase()}" }
        val next = z.nextStart(time) ?: return "Not active"
        val day = when (next.toLocalDate()) {
            time.toLocalDate() -> "today"
            time.toLocalDate().plusDays(1) -> "tomorrow"
            else -> next.format(DAY)
        }
        return "Not active · next: $day, ${next.format(CLOCK_12).lowercase()}"
    }

    /** The zone's whole timeline, for its dialog. */
    fun describe(z: Zone, time: LocalDateTime): String = buildString {
        append(now(z, time)).append("\n\n")
        append("${z.limitKmh} km/h, ${hours(z)}, on school days.\n\n")
        val terms = SchoolCalendar.terms(z.western).filter { !it.to.isBefore(time.toLocalDate()) }.map { it.from to it.to }.take(4)
            .ifEmpty { z.terms.filter { !it.to.isBefore(time.toLocalDate()) }.map { it.from to it.to } }
        if (terms.isEmpty()) append("Term dates for after ${datesUntil?.format(DAY_YEAR) ?: "now"} aren't published yet: until they are, it counts as running every weekday.")
        else {
            append("School terms: ")
            append(terms.joinToString(" · ") { "${it.first.format(DAY_MONTH)} - ${it.second.format(DAY_YEAR)}" })
            append(".")
        }
        append("\n\nSource: Transport for NSW school zones (CC BY 4.0), checked monthly; NSW Department of Education term dates.")
    }

    /**
     * `limit|HH:MM-HH:MM,HH:MM-HH:MM|from:to:days;...|lat lon;lat lon;...`; null for a comment or a line that
     * does not read.
     */
    fun parse(line: String): Zone? {
        if (line.isBlank() || line.startsWith("#")) return null
        val p = line.split('|')
        if (p.size < 4) return null
        val limit = p[0].trim().toIntOrNull()?.takeIf { it in 5..130 } ?: return null
        val windows = p[1].split(',').mapNotNull { w ->
            val (a, b) = w.split('-').takeIf { it.size == 2 } ?: return@mapNotNull null
            val from = minutes(a) ?: return@mapNotNull null
            val to = minutes(b) ?: return@mapNotNull null
            if (to > from) from until to else null
        }
        if (windows.isEmpty()) return null
        val terms = p[2].split(';').mapNotNull { t ->
            val q = t.split(':')
            if (q.size != 3) return@mapNotNull null
            val from = runCatching { LocalDate.parse(q[0]) }.getOrNull() ?: return@mapNotNull null
            val to = runCatching { LocalDate.parse(q[1]) }.getOrNull() ?: return@mapNotNull null
            Term(from, to, days(q[2]) ?: return@mapNotNull null)
        }
        val points = p[3].split(';').mapNotNull { pt ->
            val q = pt.trim().split(' ')
            val lat = q.getOrNull(0)?.toDoubleOrNull() ?: return@mapNotNull null
            val lon = q.getOrNull(1)?.toDoubleOrNull() ?: return@mapNotNull null
            lat to lon
        }
        if (points.size < 3) return null
        return Zone(limit, windows, terms, DoubleArray(points.size) { points[it].first }, DoubleArray(points.size) { points[it].second })
    }

    private fun minutes(clock: String): Int? {
        val (h, m) = clock.trim().split(':').takeIf { it.size == 2 } ?: return null
        val hours = h.toIntOrNull() ?: return null
        val mins = m.toIntOrNull() ?: return null
        return if (hours in 0..24 && mins in 0..59) hours * 60 + mins else null
    }

    /** Cron day-of-week: `1-5`, `1,3,5`; 0 and 7 are both Sunday. */
    private fun days(spec: String): Set<DayOfWeek>? {
        val out = HashSet<DayOfWeek>()
        for (part in spec.split(',')) {
            val range = part.split('-')
            val from = range[0].trim().toIntOrNull() ?: return null
            val to = range.getOrNull(1)?.trim()?.toIntOrNull() ?: from
            if (from !in 0..7 || to !in 0..7 || to < from) return null
            for (d in from..to) out += if (d == 0 || d == 7) DayOfWeek.SUNDAY else DayOfWeek.of(d)
        }
        return out
    }

    // ---- Refreshing from Transport for NSW (ported from ESMERTRAFFIC) ----

    private fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)

    private fun <T> get(url: String, timeoutMs: Int, read: (java.io.InputStream) -> T): T {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000
            c.readTimeout = timeoutMs
            c.setRequestProperty("User-Agent", USER_AGENT)
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} from ${URL(url).host}")
            return c.inputStream.use(read)
        } finally {
            c.disconnect()
        }
    }

    private fun refresh(context: Context) {
        lastAttemptMs = System.currentTimeMillis()
        try {
            val url = get(PACKAGE, 60_000) { schoolZonesUrl(it) } ?: throw IOException("No school zones file in the speed zones dataset")
            val f = File(context.filesDir, FILE_NAME)
            val tmp = File(context.filesDir, "$FILE_NAME.tmp")
            val written = get(url, 180_000) { input ->
                tmp.bufferedWriter().use { w ->
                    w.write("# NSW school zones, Transport for NSW (CC BY 4.0), fetched ${LocalDate.now()}\n")
                    ZipInputStream(input).use { zip ->
                        var entry = zip.nextEntry
                        var n = 0
                        while (entry != null) {
                            if (entry.name.endsWith(".json", ignoreCase = true)) n += convert(zip, w)
                            entry = zip.nextEntry
                        }
                        n
                    }
                }
            }
            // A download that came back with next to nothing is not a reason to lose the zones there are.
            if (written < 100) throw IOException("Only $written school zones in the download")
            if (!tmp.renameTo(f)) { f.delete(); tmp.renameTo(f) }
            synchronized(this) { read(context) }
        } catch (e: Exception) {
            android.util.Log.w(TAG, "refresh failed", e)
        }
    }

    private fun schoolZonesUrl(input: java.io.InputStream): String? {
        var found: String? = null
        JsonReader(InputStreamReader(input, Charsets.UTF_8)).use { r ->
            r.beginObject()
            while (r.hasNext()) {
                if (r.nextName() != "result") { r.skipValue(); continue }
                r.beginObject()
                while (r.hasNext()) {
                    if (r.nextName() != "resources") { r.skipValue(); continue }
                    r.beginArray()
                    while (r.hasNext()) {
                        var name = ""
                        var url = ""
                        r.beginObject()
                        while (r.hasNext()) {
                            when (r.nextName()) {
                                "name" -> name = r.stringOrEmpty()
                                "url" -> url = r.stringOrEmpty()
                                else -> r.skipValue()
                            }
                        }
                        r.endObject()
                        if (name.contains("school zone", ignoreCase = true) && url.endsWith(".zip", ignoreCase = true)) found = url
                    }
                    r.endArray()
                }
                r.endObject()
            }
            r.endObject()
        }
        return found
    }

    /** SchoolZones.json - an array of zones - into lines of the file; returns how many. */
    private fun convert(input: java.io.InputStream, w: Writer): Int {
        var n = 0
        // Not closed: closing it would close the zip under it.
        val r = JsonReader(InputStreamReader(input, Charsets.UTF_8))
        r.beginArray()
        while (r.hasNext()) {
            val props = HashMap<String, String>()
            val rings = ArrayList<List<Pair<Double, Double>>>()
            r.beginObject()
            while (r.hasNext()) {
                val k = r.nextName()
                when {
                    k == "json_geometry" -> readRings(r, rings)
                    r.peek() == JsonToken.STRING -> props[k] = r.nextString()
                    else -> r.skipValue()
                }
            }
            r.endObject()
            if (props["SZ_STATUS"] != "Existing" || rings.isEmpty()) continue
            val limit = props["SZ_SPEED"]?.filter(Char::isDigit)?.toIntOrNull()?.takeIf { it in 5..130 } ?: continue
            val times = window(props["START_TIME_AM"], props["END_TIME_AM"]) + "," + window(props["START_TIME_PM"], props["END_TIME_PM"])
            val terms = CALENDAR.findAll(props["OP_CAL"].orEmpty())
                .joinToString(";") { "${it.groupValues[1]}:${it.groupValues[2]}:${it.groupValues[3]}" }
            for (ring in rings) {
                val kept = simplify(ring)
                if (kept.size < 3) continue
                w.write("$limit|$times|$terms|")
                w.write(kept.joinToString(";") { (lat, lon) -> String.format(Locale.ROOT, "%.5f %.5f", lat, lon) })
                w.write("\n")
                n++
            }
        }
        r.endArray()
        return n
    }

    /** Outer rings of a Polygon or MultiPolygon, as (lat, lon). */
    private fun readRings(r: JsonReader, out: MutableList<List<Pair<Double, Double>>>) {
        if (r.peek() == JsonToken.NULL) { r.nextNull(); return }
        var type = ""
        r.beginObject()
        while (r.hasNext()) {
            when (r.nextName()) {
                "type" -> type = r.nextString()
                "coordinates" -> {
                    r.beginArray()
                    when (type) {
                        "Polygon" -> { out += readRing(r); while (r.hasNext()) r.skipValue() }
                        "MultiPolygon" -> while (r.hasNext()) {
                            r.beginArray()
                            out += readRing(r)
                            while (r.hasNext()) r.skipValue()
                            r.endArray()
                        }
                        else -> while (r.hasNext()) r.skipValue()
                    }
                    r.endArray()
                }
                else -> r.skipValue()
            }
        }
        r.endObject()
    }

    private fun readRing(r: JsonReader): List<Pair<Double, Double>> {
        val out = ArrayList<Pair<Double, Double>>()
        r.beginArray()
        while (r.hasNext()) {
            r.beginArray()
            val lon = r.nextDouble()
            val lat = r.nextDouble()
            while (r.hasNext()) r.skipValue()
            r.endArray()
            out += lat to lon
        }
        r.endArray()
        return out
    }

    private val CALENDAR = Regex("""StartDate='([0-9-]+)'\s+EndDate='([0-9-]+)'\s+Recurrence='[^']*?\s([0-9,-]+)\s*\*?'""")
    private val CLOCK = Regex("""(\d{1,2}):(\d{2})\s*([AP]M)?""", RegexOption.IGNORE_CASE)

    /** "08:00 AM", "09:30 AM" as 08:00-09:30; blank when either is missing. */
    internal fun window(from: String?, to: String?): String {
        val a = clock24(from)
        val b = clock24(to)
        return if (a.isEmpty() || b.isEmpty()) "" else "$a-$b"
    }

    private fun clock24(s: String?): String {
        val m = CLOCK.find(s?.trim().orEmpty()) ?: return ""
        var h = m.groupValues[1].toInt()
        val ampm = m.groupValues[3].uppercase()
        if (ampm == "PM" && h < 12) h += 12
        if (ampm == "AM" && h == 12) h = 0
        return String.format(Locale.ROOT, "%02d:%s", h, m.groupValues[2])
    }

    /** Douglas-Peucker to 3 m, as the build tool does: the outlines come with far more points than a lookup needs. */
    private fun simplify(points: List<Pair<Double, Double>>): List<Pair<Double, Double>> {
        if (points.size < 3) return points
        val keep = BooleanArray(points.size)
        keep[0] = true
        keep[points.size - 1] = true
        val stack = ArrayDeque<Pair<Int, Int>>()
        stack += 0 to points.size - 1
        while (stack.isNotEmpty()) {
            val (a, b) = stack.removeLast()
            var worst = -1.0
            var at = -1
            for (i in a + 1 until b) {
                val d = LimitGeo.distanceToSegment(points[i].first, points[i].second, points[a].first, points[a].second, points[b].first, points[b].second)
                if (d > worst) { worst = d; at = i }
            }
            if (at > 0 && worst > 3.0) {
                keep[at] = true
                stack += a to at
                stack += at to b
            }
        }
        return points.filterIndexed { i, _ -> keep[i] }
    }

    private fun JsonReader.stringOrEmpty(): String = if (peek() == JsonToken.NULL) { nextNull(); "" } else nextString()
}
