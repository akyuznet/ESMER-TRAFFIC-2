package com.rfsentinel.app.ui

/**
 * The waves growing out of an upcoming alert ([com.rfsentinel.app.alpr.UpcomingAlerts]), like a sonar ping:
 * [RINGS] yellow rings, evenly spaced in time, each growing from the icon outwards and fading as it goes.
 */
object Ripple {
    const val RINGS = 2
    const val PERIOD_MS = 2_000L
    /** Between two frames of the waves on the phone map: about 15 a second (each frame redraws the whole map). */
    const val FRAME_MS = 66L
    /** Ring sizes, in dp: from just around the icon to well beyond it. */
    const val FROM_DP = 12f
    const val TO_DP = 112f
    /** Bright yellow inside, a deeper amber edge so the rings still stand out on the light map. */
    const val FILL = 0xFFFFD600.toInt()
    const val EDGE = 0xFFFFAB00.toInt()
    const val EDGE_DP = 4f

    /** How far ring [i] has grown (0 just started, 1 gone) at [nowMs]. */
    fun phase(i: Int, nowMs: Long): Float = ((nowMs % PERIOD_MS).toFloat() / PERIOD_MS + i.toFloat() / RINGS) % 1f

    fun radiusDp(phase: Float): Float = FROM_DP + (TO_DP - FROM_DP) * phase

    /** Fill and edge opacity: strongest as the ring leaves the icon, gone as it reaches its full size. */
    fun fillAlpha(phase: Float): Float = 0.5f * (1f - phase)
    fun edgeAlpha(phase: Float): Float = Math.pow((1f - phase).toDouble(), 0.6).toFloat()
}
