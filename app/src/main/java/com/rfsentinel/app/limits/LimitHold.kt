package com.rfsentinel.app.limits

/**
 * Keeps the last known speed limit while none is found (off the NSW data's roads, a junction the heading doesn't
 * settle, a gap between route limits): the map's sign and the warnings go on using it, marked [RoadLimits.Limit.held],
 * until a new limit is found. No time or distance cut-off; in memory only, so nothing outlives the app.
 *
 * A school zone's limit is never held: a lookup finds it whenever the zone and its hours apply, so when nothing is found
 * it no longer does. The road's own limit is held in its place (the one found with the zone, else the last road limit
 * known before it), or nothing when no road limit is known.
 */
class LimitHold {
    /** The last limit found (school zone or not). */
    private var last: RoadLimits.Limit? = null
    /** The last road limit found, not a school zone's: what is held once a school zone stops applying. */
    private var roadKmh: Int? = null

    /**
     * One lookup's result: [found], the limit in force here now (null: none found); [foundRoadKmh], the road's own limit
     * under a school zone found here, if known. Returns the limit to show and warn with: [found] itself, else the held
     * one, or null when none is known.
     */
    @Synchronized
    fun update(found: RoadLimits.Limit?, foundRoadKmh: Int? = null): RoadLimits.Limit? {
        if (found != null) {
            val fresh = found.copy(held = false)
            last = fresh
            val road = if (fresh.school) foundRoadKmh else fresh.kmh
            if (road != null && road > 0) roadKmh = road
            return fresh
        }
        val l = last ?: return null
        if (l.school) last = roadKmh?.let { RoadLimits.Limit(it, school = false) }
        return last?.copy(held = true)
    }

    /** Forgets everything (tests). */
    @Synchronized
    fun clear() { last = null; roadKmh = null }
}
