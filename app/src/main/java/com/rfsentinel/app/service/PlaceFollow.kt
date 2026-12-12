package com.rfsentinel.app.service

/**
 * The follow check for a tire sensor that keeps turning up along your way (after Chasing Your Tail's
 * multi-location tracking): one heard at [MIN_PLACES] or more separate places within [WINDOW_MS], even with
 * gaps between, is on a car following you.
 *
 * A place is where *you* were when it was heard, so a car parked by a road you pass twice is one place.
 * Kept in memory only, and forgotten after [WINDOW_MS].
 */
class PlaceFollow {

    private class Visit(val at: Long, val lat: Double, val lon: Double)

    private val visits = HashMap<String, ArrayDeque<Visit>>()
    /** When each sensor's follow alert was given: once per [WINDOW_MS], however often it drops out and returns. */
    private val alerted = HashMap<String, Long>()

    /** [key] was heard with you at [lat], [lon]. */
    fun heard(key: String, now: Long, lat: Double, lon: Double) {
        val list = visits.getOrPut(key) { ArrayDeque() }
        val last = list.lastOrNull()
        if (last != null && now - last.at < SAMPLE_MS) return
        list.addLast(Visit(now, lat, lon))
        while (list.isNotEmpty() && now - list.first().at > WINDOW_MS) list.removeFirst()
        if (visits.size > MAX_KEYS) {
            visits.entries.removeIf { now - (it.value.lastOrNull()?.at ?: 0L) > WINDOW_MS }
            // Still too many: one heard at the fewest places goes, the longest ago of those (a HashMap's first key is any
            // one, maybe a follower about to be caught).
            if (visits.size > MAX_KEYS) visits.entries.minWithOrNull(compareBy({ it.value.size }, { it.value.lastOrNull()?.at ?: 0L }))
                ?.let { visits.remove(it.key) }
            alerted.entries.removeIf { now - it.value > WINDOW_MS }
        }
    }

    /**
     * How many separate places [key] was heard at, when that makes it a follower: at least
     * [MIN_PLACES], spread over [minDurationMs] and [minDistanceM]. Else 0.
     */
    fun places(key: String, minDurationMs: Long, minDistanceM: Double): Int {
        val list = visits[key] ?: return 0
        if (list.size < MIN_PLACES || list.last().at - list.first().at < minDurationMs) return 0
        val places = ArrayList<Visit>()
        for (v in list) if (places.none { metres(it, v) < PLACE_RADIUS_M }) places += v
        if (places.size < MIN_PLACES) return 0
        val spread = places.maxOf { a -> places.maxOf { b -> metres(a, b) } }
        return if (spread >= minDistanceM) places.size else 0
    }

    /** True once per [WINDOW_MS] when [key] is a follower by [places]: time to alert. */
    fun follower(key: String, now: Long, minDurationMs: Long, minDistanceM: Double): Boolean {
        if (alerted[key]?.let { now - it < WINDOW_MS } == true) return false
        if (places(key, minDurationMs, minDistanceM) == 0) return false
        alerted[key] = now
        return true
    }

    private fun metres(a: Visit, b: Visit): Double {
        val r = 6_371_000.0
        val dLat = Math.toRadians(b.lat - a.lat)
        val dLon = Math.toRadians(b.lon - a.lon) * Math.cos(Math.toRadians((a.lat + b.lat) / 2))
        return r * Math.sqrt(dLat * dLat + dLon * dLon)
    }

    companion object {
        const val MIN_PLACES = 3
        const val PLACE_RADIUS_M = 300.0
        const val WINDOW_MS = 2 * 60 * 60_000L
        /** At most one visit a minute per sensor. */
        private const val SAMPLE_MS = 60_000L
        private const val MAX_KEYS = 500
    }
}
