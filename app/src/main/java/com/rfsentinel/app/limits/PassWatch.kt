package com.rfsentinel.app.limits

import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.data.PassLog
import kotlin.math.cos
import kotlin.math.sqrt

/**
 * Which warned spots you drive past, for the passed alerts log ([PassLog]): speed and red-light cameras, Waze police
 * reports and Waze mobile speed cameras that warned and are on your road ([UpcomingAlerts] spots with
 * [UpcomingAlerts.Close] info; plate readers, school zones, other Waze reports and spots off your road have none).
 *
 * A spot is watched from when it warns. The closest you get to it is followed fix by fix, along the straight line
 * between two fixes too, so a sparse fix doesn't hide a pass. Once you are [LEAVE_M] further away than at your closest
 * fix, the spot was passed if that closest approach was within [PASS_RADIUS_M]: one [Pass], with the time, your speed
 * and the limit at that closest fix. A spot you never got that near (you turned off before it) gives none, and is
 * forgotten once you are [FORGET_AWAY_M] further away than your closest or after [TRACK_MAX_MS].
 *
 * A passed spot isn't watched again until you have been more than [REARM_M] away from it, so waiting near it (a jam, a
 * red light, parked) never logs it twice. Each fix costs a distance per spot watched, and the road's limit is asked for
 * only when a new closest fix is within [LIMIT_NEAR_M] of a spot without a camera limit.
 *
 * Not thread-safe: one caller (the service's fixes, on one thread).
 */
class PassWatch {

    /** A spot watched: what it is, where, the camera's own limit (null: unknown, or not a camera) and the road's name if known. */
    data class Target(val key: String, val type: PassLog.Type, val lat: Double, val lon: Double, val cameraLimitKmh: Int?, val road: String?)

    /**
     * A spot passed. At the fix closest to it: [time], your [speedKmh] (null: the fix had no speed) and the [limit] kept
     * ([PassLog.chooseLimit]; null: none known). [closestM]: how near your path came to it.
     */
    data class Pass(val target: Target, val time: Long, val speedKmh: Float?, val limit: PassLog.Limit?, val closestM: Double)

    private class Track(val target: Target, val since: Long) {
        /** The closest your path came (between fixes too). */
        var pathM = Double.MAX_VALUE
        /** The closest fix, and what it saw. */
        var fixM = Double.MAX_VALUE
        var time = 0L
        var speedKmh: Float? = null
        var limit: PassLog.Limit? = null
        /** [limit] was worked out for the closest fix. */
        var limitSet = false
    }

    private class Done(val lat: Double, val lon: Double, val at: Long)

    private val tracks = HashMap<String, Track>()
    /** Spots passed (logged): not watched again until you're [REARM_M] away from them. */
    private val done = HashMap<String, Done>()

    private var prevLat = Double.NaN
    private var prevLon = Double.NaN
    private var prevAt = 0L

    /** Spots being watched now (tests). */
    val watching: Int get() = tracks.size

    /**
     * A new fix. [spots]: those warning now ([UpcomingAlerts.current]). [speedMs]: null when the fix has no speed.
     * [roadLimit]: the road's limit at this fix ([RoadLimits.current]); asked at most once a fix, and only when needed.
     * [roadOf]: a spot's road name, asked once when it starts being watched. Returns the spots passed at this fix.
     */
    fun onFix(spots: List<UpcomingAlerts.Spot>, lat: Double, lon: Double, speedMs: Float?, now: Long,
              roadLimit: () -> RoadLimits.Limit?, roadOf: (String) -> String? = { null }): List<Pass> {
        try {
            if (done.isNotEmpty()) done.entries.removeIf { (_, d) ->
                now - d.at > DONE_MAX_MS || LimitGeo.distanceMetres(lat, lon, d.lat, d.lon) > REARM_M
            }
            for (s in spots) {
                if (s.key in tracks || s.key in done) continue
                val type = PassLog.typeOf(s.close) ?: continue
                tracks[s.key] = Track(Target(s.key, type, s.lat, s.lon, s.close?.limitKmh, roadOf(s.key)), now)
            }
            if (tracks.isEmpty()) return emptyList()

            var road: RoadLimits.Limit? = null
            var roadAsked = false
            fun limitFor(t: Target): PassLog.Limit? {
                if (t.cameraLimitKmh == null && !roadAsked) { road = runCatching(roadLimit).getOrNull(); roadAsked = true }
                return PassLog.chooseLimit(t.cameraLimitKmh, road)
            }

            val segment = !prevLat.isNaN() && now - prevAt in 0..SEGMENT_MAX_MS
            var passed: MutableList<Pass>? = null
            val it = tracks.values.iterator()
            while (it.hasNext()) {
                val t = it.next()
                val g = t.target
                val d = LimitGeo.distanceMetres(lat, lon, g.lat, g.lon)
                val path = if (segment) minOf(d, segmentM(prevLat, prevLon, lat, lon, g.lat, g.lon)) else d
                if (path < t.pathM) t.pathM = path
                when {
                    d < t.fixM -> {
                        t.fixM = d; t.time = now; t.speedKmh = speedMs?.let { it * 3.6f }
                        t.limitSet = g.cameraLimitKmh != null || d <= LIMIT_NEAR_M
                        t.limit = if (t.limitSet) limitFor(g) else null
                    }
                    d > t.fixM + LEAVE_M && t.pathM <= PASS_RADIUS_M -> {
                        it.remove()
                        done[g.key] = Done(g.lat, g.lon, now)
                        // The closest fix was too far out to ask for the road's limit (a long gap between fixes): it is asked here.
                        val limit = if (t.limitSet) t.limit else limitFor(g)
                        (passed ?: ArrayList<Pass>().also { passed = it }) += Pass(g, t.time, t.speedKmh, limit, t.pathM)
                    }
                    d > t.fixM + FORGET_AWAY_M || now - t.since > TRACK_MAX_MS -> it.remove() // never came near enough
                }
            }
            return passed ?: emptyList()
        } finally {
            prevLat = lat; prevLon = lon; prevAt = now
        }
    }

    /** Forgets everything (the log turned off, the scan stopped). */
    fun clear() {
        tracks.clear(); done.clear()
        prevLat = Double.NaN; prevLon = Double.NaN; prevAt = 0L
    }

    companion object {
        /** Your path came this near: you passed it. A road's width, a camera on its pole beside it and the GPS's error. */
        const val PASS_RADIUS_M = 50.0
        /** This much further than your closest fix: you're moving away (more than a fix's wander while standing still). */
        const val LEAVE_M = 25.0
        /** A passed spot is watched again only once you've been this far from it. */
        const val REARM_M = 300.0
        /** The road's limit is looked up for a closest fix this near a spot (a fix every 3 s at 110 km/h is ~90 m apart). */
        const val LIMIT_NEAR_M = 150.0
        /** A spot you never got near is forgotten this much further away than your closest... */
        const val FORGET_AWAY_M = 1_000.0
        /** ...or this long after it warned. */
        const val TRACK_MAX_MS = 20 * 60_000L
        /** A passed spot is held this long at most (it is let go sooner, once you're [REARM_M] away). */
        const val DONE_MAX_MS = 2 * 60 * 60_000L
        /** Two fixes further apart in time than this aren't joined by a line (the GPS was gone too long to guess the way). */
        const val SEGMENT_MAX_MS = 90_000L

        /** How near the straight line from fix A to fix B comes to spot S, in metres (flat, fine over a few km). */
        internal fun segmentM(aLat: Double, aLon: Double, bLat: Double, bLon: Double, sLat: Double, sLon: Double): Double {
            val kx = 111_320.0 * cos(Math.toRadians(sLat))
            val ky = 110_540.0
            val ax = (aLon - sLon) * kx; val ay = (aLat - sLat) * ky
            val dx = (bLon - aLon) * kx; val dy = (bLat - aLat) * ky
            val len2 = dx * dx + dy * dy
            val t = if (len2 <= 0.0) 0.0 else (-(ax * dx + ay * dy) / len2).coerceIn(0.0, 1.0)
            val px = ax + t * dx; val py = ay + t * dy
            return sqrt(px * px + py * py)
        }
    }
}
