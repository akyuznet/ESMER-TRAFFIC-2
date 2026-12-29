package com.rfsentinel.app.limits

import android.content.Context
import android.location.Location
import java.time.LocalDateTime
import kotlin.math.floor

/**
 * The posted speed limit where you are, for the over-speed warning and the map's speedometer:
 *
 *  1. NSW: Transport for NSW's speed zones, built into the app ([NswSpeedLimits], from ESMERTRAFFIC) - offline -
 *     with a school zone's lower limit during its hours on school days ([SchoolZones]).
 *  2. Elsewhere: the route's limits while navigating, or the route server's answer for the road you're on when
 *     Settings > Map > speed limit without a destination is on ([com.rfsentinel.app.nav.SpeedLimits]).
 *
 * When none knows, the last limit found is kept ([LimitHold], shared by the map screen and the warnings).
 */
object RoadLimits {

    /** Tile size in degrees (about 5.5 km north-south): the built-in file's. */
    const val TILE = 0.05

    /** Below this the GPS heading is drift, not a direction of travel. */
    private const val HEADING_KMH = 8f

    /** [held]: none was found here; the last one found, kept until a new one is (the map's sign shows it faded). */
    data class Limit(val kmh: Int, val school: Boolean, val held: Boolean = false)

    /** The last limit found, kept while none is; one for the map screen and the service alike. */
    private val hold = LimitHold()

    fun key(lat: Double, lon: Double): Long {
        val x = floor(lat / TILE).toLong()
        val y = floor(lon / TILE).toLong()
        return x * 100_000L + y
    }

    @Volatile private var nsw: NswSpeedLimits? = null
    @Volatile private var nswTried = false

    /** Opens the built-in data (cheap: the file is mapped, not read) and loads the school zones; call off the main thread. */
    fun prepare(context: Context) {
        val app = context.applicationContext
        nsw(app)
        SchoolZones.load(app)
    }

    private fun nsw(context: Context): NswSpeedLimits? {
        if (nswTried) return nsw
        synchronized(this) {
            if (!nswTried) {
                nsw = runCatching { NswSpeedLimits.open(context.applicationContext) }
                    .onFailure { android.util.Log.w("RoadLimits", "no built-in NSW limits", it) }.getOrNull()
                nswTried = true
            }
        }
        return nsw
    }

    /** NSW's limit (school zone included) at a position, or null outside NSW's data / off its roads. */
    fun nswLimitAt(context: Context, lat: Double, lon: Double, heading: Float = -1f, now: LocalDateTime = SchoolZones.localTime(lat, lon)): Limit? =
        nswLookup(context, lat, lon, heading, now).first

    /** NSW's limit at a position, and the road's own limit there (differs under a school zone; null when off its roads). */
    private fun nswLookup(context: Context, lat: Double, lon: Double, heading: Float, now: LocalDateTime): Pair<Limit?, Int?> {
        val base = nsw(context)?.limitAt(lat, lon, heading = heading)?.takeIf { it > 0 }
        val school = if (SchoolZones.loaded) SchoolZones.limitAt(lat, lon, now) else null
        val limit = when {
            school != null && (base == null || school < base) -> Limit(school, true)
            base != null -> Limit(base, false)
            else -> null
        }
        return limit to base
    }

    /**
     * The limit in force for a fix, from the best source there is; when none knows, the last one found, marked
     * [Limit.held] (never a school zone's that no longer applies: see [LimitHold]); null when none was ever found.
     */
    fun current(context: Context, loc: Location, now: LocalDateTime = SchoolZones.localTime(loc.latitude, loc.longitude)): Limit? {
        val kmh = if (loc.hasSpeed()) loc.speed * 3.6f else 0f
        val heading = if (loc.hasBearing() && kmh >= HEADING_KMH) loc.bearing else -1f
        val (nswLimit, nswRoad) = nswLookup(context, loc.latitude, loc.longitude, heading, now)
        if (nswLimit != null) return hold.update(nswLimit, nswRoad)
        val other = when {
            com.rfsentinel.app.nav.Navigator.active -> com.rfsentinel.app.nav.Navigator.speedLimitKmh()
            com.rfsentinel.app.util.Prefs.mapSpeedLimitLive(context) -> com.rfsentinel.app.nav.SpeedLimits.Live.now(loc.latitude, loc.longitude)
            else -> null
        }
        return hold.update(other?.takeIf { it > 0 }?.let { Limit(it, false) })
    }

    /** Tests: forget the held limit. */
    internal fun forgetHeld() = hold.clear()

    /** What is said when you're over: "Speed limit 60" (or "School zone, speed limit 40"). */
    fun phrase(limit: Limit): String {
        val base = if (limit.kmh % 10 == 0 && limit.kmh in 10..130) "Speed limit ${limit.kmh}" else "Over the speed limit"
        return if (limit.school) "School zone, " + base.replaceFirstChar { it.lowercase() } else base
    }
}
