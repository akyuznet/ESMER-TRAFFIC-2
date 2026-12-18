package com.rfsentinel.app.limits

import com.rfsentinel.app.alpr.UpcomingAlerts

/**
 * The second, louder warning: still over the limit [ETA_S] seconds or so before a speed or red-light camera, a
 * police report or a school zone that already warned ([UpcomingAlerts] spots with [UpcomingAlerts.Close] info). Over
 * means more than the over-speed margin above the camera's own limit, else the road's. Once per spot. Only the kinds
 * of spot it's turned on for count (Settings > Slow down siren for).
 */
class CloseWarning {
    private val warned = HashMap<String, Long>()

    /**
     * The spot to warn about now and the limit you are over, or null. [sources]: the kinds of spot the warning is on
     * for; any other spot is left alone. [roadLimitKmh]: the posted limit here, if known.
     */
    fun check(spots: List<UpcomingAlerts.Spot>, sources: Set<UpcomingAlerts.Close.Source>, lat: Double, lon: Double,
              speedMs: Float, roadLimitKmh: Int?, deltaKmh: Int, now: Long): Pair<UpcomingAlerts.Spot, Int>? {
        warned.entries.removeIf { now - it.value > FORGET_MS }
        if (speedMs < MIN_SPEED_MS) return null
        val kmh = speedMs * 3.6f
        val candidates = spots.filter { it.closeFor(sources) && it.key !in warned }
            .map { it to LimitGeo.distanceMetres(lat, lon, it.lat, it.lon) }
            .sortedBy { it.second }
        for ((s, d) in candidates) {
            if (d / speedMs > ETA_S) break // the nearest is still too far: so are the rest
            if (d > s.closestM + 1.0) continue // moving away from it
            val limit = s.close!!.limitKmh ?: roadLimitKmh ?: continue
            if (kmh <= limit + deltaKmh) continue
            warned[s.key] = now
            return s to limit
        }
        return null
    }

    companion object {
        /** About 5 s away; a little more, as a fix only comes every second or so. */
        const val ETA_S = 6.0
        /** Below ~20 km/h it's not a speeding warning. */
        const val MIN_SPEED_MS = 5.5f
        const val FORGET_MS = 10 * 60_000L
    }
}
