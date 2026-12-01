package com.rfsentinel.app.limits

import java.time.LocalDateTime

/**
 * When to warn about a school zone: one running now ([SchoolZones.Zone.runningAt]) that you're inside, or about to
 * drive into - a point up to [LOOK_AHEAD_S] seconds ahead along your heading falls in it. Once per zone while you're
 * in or near it; again after [REPEAT_MS] away.
 */
class SchoolZoneWatch {
    /** Each zone warned about, and when it last was in reach. */
    private val warned = HashMap<Int, Long>()

    /** [lat] / [lon]: where you are, or the point ahead that is in the zone. */
    class Event(val zone: SchoolZones.Zone, val inside: Boolean, val lat: Double, val lon: Double)

    fun check(lat: Double, lon: Double, bearing: Double?, speedMs: Float, time: LocalDateTime, nowMs: Long,
              zoneAt: (Double, Double) -> SchoolZones.Zone? = { la, lo -> SchoolZones.activeAt(la, lo, time) }): Event? {
        warned.entries.removeIf { nowMs - it.value > REPEAT_MS }
        zoneAt(lat, lon)?.let { z ->
            val first = z.id !in warned
            warned[z.id] = nowMs // still in it: keep it warned
            return if (first) Event(z, true, lat, lon) else null
        }
        if (bearing == null || speedMs < MIN_SPEED_MS) return null
        val reach = (speedMs * LOOK_AHEAD_S).coerceIn(MIN_AHEAD_M, MAX_AHEAD_M)
        for (f in STEPS) {
            val (la, lo) = LimitGeo.ahead(lat, lon, bearing, reach * f)
            val z = zoneAt(la, lo) ?: continue
            val first = z.id !in warned
            warned[z.id] = nowMs
            return if (first) Event(z, false, la, lo) else null
        }
        return null
    }

    companion object {
        const val LOOK_AHEAD_S = 12.0
        const val MIN_AHEAD_M = 80.0
        const val MAX_AHEAD_M = 350.0
        private val STEPS = listOf(0.25, 0.5, 0.75, 1.0)
        const val MIN_SPEED_MS = 2f
        const val REPEAT_MS = 15 * 60_000L
    }
}
