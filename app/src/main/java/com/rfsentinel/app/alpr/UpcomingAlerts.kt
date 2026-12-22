package com.rfsentinel.app.alpr

import java.util.concurrent.ConcurrentHashMap

/**
 * Alerts ahead of you that have warned and you haven't reached yet (a camera, a Waze report): the maps draw
 * waves growing out of each ([com.rfsentinel.app.ui.Ripple]) until you pass it. A spot goes once you're moving
 * away from it - more than [PASSED_M] further than the closest you got - or after [MAX_MS]; a spot that went
 * isn't taken back for [GONE_MS], so a report still listed behind you doesn't start waving again.
 */
object UpcomingAlerts {
    data class Spot(val key: String, val lat: Double, val lon: Double, val since: Long, val closestM: Double = Double.MAX_VALUE,
                    val close: Close? = null) {
        /** True when the close warning watches this spot: it has [close] info and the warning is on for its kind. */
        fun closeFor(sources: Set<Close.Source>): Boolean = close != null && close.source in sources
    }

    /**
     * What the close warning ([com.rfsentinel.app.limits.CloseWarning]) says about a spot that enforces speed - a
     * speed or red-light camera, a police report, a school zone: "Slow down! [what]". [limitKmh]: the camera's own
     * limit, when mapped. [source]: what kind of spot it is, for Settings > Slow down siren for.
     */
    data class Close(val source: Source, val what: String, val limitKmh: Int? = null) {
        /** The kinds of spot the close warning can sound for; each has its own switch in Settings. */
        enum class Source { SPEED_CAMERA, RED_LIGHT_CAMERA, WAZE_POLICE, SCHOOL_ZONE }

        companion object {
            /** [what] for a Waze police report of a mobile speed camera (POLICE_WITH_MOBILE_CAMERA); plain police say "Police". */
            const val WAZE_MOBILE_CAMERA = "Mobile speed camera"
        }
    }

    private val spots = ConcurrentHashMap<String, Spot>()
    /** Spots that went (passed, or timed out), and when. */
    private val gone = ConcurrentHashMap<String, Long>()

    /** Changes whenever the set of spots does (the maps redraw their data then, and only animate otherwise). */
    @Volatile var version = 0
        private set

    /** Starts waving at a spot; one already waving keeps going as it is. */
    fun add(key: String, lat: Double, lon: Double, now: Long = System.currentTimeMillis(), close: Close? = null) {
        if (spots.containsKey(key)) return
        gone[key]?.let { if (now - it < GONE_MS) return else gone.remove(key) }
        spots[key] = Spot(key, lat, lon, now, close = close)
        version++
    }

    /** A spot that warned quietly (off your road) and is now on it: the close warning watches it too. */
    fun setClose(key: String, close: Close?) {
        spots.computeIfPresent(key) { _, s -> s.copy(close = close) }
    }

    fun clear() { gone.clear(); if (spots.isNotEmpty()) { spots.clear(); version++ } }

    private fun drop(key: String, now: Long) { spots.remove(key); gone[key] = now }

    /** Your new position: spots you have passed (or turned away from) go. */
    fun onFix(lat: Double, lon: Double, now: Long = System.currentTimeMillis()) {
        if (spots.isEmpty()) return
        var changed = false
        for (s in spots.values) {
            val d = com.rfsentinel.app.limits.LimitGeo.distanceMetres(lat, lon, s.lat, s.lon)
            when {
                now - s.since > MAX_MS || d > s.closestM + PASSED_M -> { drop(s.key, now); changed = true }
                d < s.closestM -> spots[s.key] = s.copy(closestM = d)
            }
        }
        if (changed) version++
        gone.entries.removeIf { now - it.value > GONE_MS }
    }

    fun current(now: Long = System.currentTimeMillis()): List<Spot> {
        val old = spots.values.filter { now - it.since > MAX_MS }
        if (old.isNotEmpty()) { old.forEach { drop(it.key, now) }; version++ }
        return spots.values.toList()
    }

    /**
     * True while a spot the close warning watches is ahead (the GPS then gives a fix every second). [sources]: the
     * kinds of spot it's turned on for ([com.rfsentinel.app.util.Prefs.closeWarningSources]).
     */
    fun anyClose(sources: Set<Close.Source>): Boolean = spots.values.any { it.closeFor(sources) }

    const val PASSED_M = 30.0
    const val MAX_MS = 3 * 60_000L
    const val GONE_MS = 10 * 60_000L
}
