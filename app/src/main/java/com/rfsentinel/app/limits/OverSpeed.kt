package com.rfsentinel.app.limits

/**
 * When to warn about speeding, ESMERTRAFFIC's (ESMERVISION's) rule: more than [deltaKmh] over the limit for
 * [SUSTAIN_MS] - a momentary spike is not speeding - then again only after [COOLDOWN_MS] while it lasts, so a
 * steady stretch over the limit doesn't nag. A lower limit (into a school zone, off the motorway) warns again
 * at once. Below [minSpeedKmh] (0 = no minimum) there is no warning at all, however far over the limit.
 */
class OverSpeed {
    /** When you went over the limit, or null while you are not. */
    private var overSince: Long? = null
    private var lastAlert = NEVER
    private var lastAlertLimit = 0

    /** True when this fix should warn. [limitKmh] 0 or less means no limit is known. */
    fun shouldAlert(speedKmh: Float, limitKmh: Int, deltaKmh: Int, now: Long, minSpeedKmh: Int = 0): Boolean {
        val over = limitKmh > 0 && speedKmh > limitKmh + deltaKmh && speedKmh >= minSpeedKmh
        if (!over) { overSince = null; return false }
        val since = overSince ?: now.also { overSince = it }
        if (now - since < SUSTAIN_MS) return false
        val lowerLimit = lastAlertLimit > 0 && limitKmh < lastAlertLimit
        if (!lowerLimit && now - lastAlert < COOLDOWN_MS) return false
        lastAlert = now
        lastAlertLimit = limitKmh
        return true
    }

    fun reset() { overSince = null }

    /** A louder warning just said it (the close warning): no over-speed warning for the next minute at this limit. */
    fun heldOff(now: Long, limitKmh: Int) { lastAlert = now; lastAlertLimit = limitKmh }

    companion object {
        const val SUSTAIN_MS = 4_000L
        /** No warning yet: long enough ago that the first one isn't held back. */
        private const val NEVER = Long.MIN_VALUE / 2
        const val COOLDOWN_MS = 60_000L
        const val DEFAULT_DELTA_KMH = 4
        val DELTA_RANGE = 0..20
        /** "Don't warn below": 0 (off) to 100 km/h, in fives. */
        val MIN_SPEED_RANGE = 0..100
        const val DEFAULT_MIN_SPEED_KMH = 0
    }
}
