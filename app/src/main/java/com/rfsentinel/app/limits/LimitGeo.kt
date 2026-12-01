package com.rfsentinel.app.limits

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Distances and bearings for the speed limits, from ESMERTRAFFIC (ESMERUI's RoadData). */
object LimitGeo {

    const val METRES_PER_DEGREE = 111_320.0

    /** How far a road may turn from the direction of travel and still be the one being driven. */
    private const val MAX_ALONG_DEGREES = 45.0
    private const val CROSSING_PENALTY_METRES = 20.0
    private const val EARTH_RADIUS_M = 6_371_000.0

    fun distanceMetres(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dp = Math.toRadians(lat2 - lat1)
        val dl = Math.toRadians(lon2 - lon1)
        val a = sin(dp / 2) * sin(dp / 2) + cos(p1) * cos(p2) * sin(dl / 2) * sin(dl / 2)
        return 2 * EARTH_RADIUS_M * atan2(sqrt(a), sqrt(1 - a))
    }

    /** Initial compass bearing from the first point to the second, 0-360. */
    fun bearingDegrees(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360.0) % 360.0
    }

    /** Smallest angle between two compass bearings, 0-180. */
    fun angleBetween(a: Double, b: Double): Double = abs(((a - b) + 540.0) % 360.0 - 180.0)

    /**
     * The point [metres] along [bearing] from a position, in a local flat
     * projection: good to a few metres over the couple of kilometres it is used for.
     */
    fun ahead(lat: Double, lon: Double, bearing: Double, metres: Double): Pair<Double, Double> {
        val b = Math.toRadians(bearing)
        val dLat = metres * cos(b) / METRES_PER_DEGREE
        val dLon = metres * sin(b) / (METRES_PER_DEGREE * cos(Math.toRadians(lat)))
        return (lat + dLat) to (lon + dLon)
    }

    /**
     * Index of the segment nearest a position within [maxMetres], or -1.
     * [coords] holds lat1, lon1, lat2, lon2 per segment. Each is box-tested
     * first: a tile has thousands and this runs on every fix.
     *
     * Given the direction of travel, a road running across it counts as
     * [CROSSING_PENALTY_METRES] further away. At a junction the side street's
     * line is often the nearest, and without this the limit would flick to the
     * side street's as the car passes it.
     */
    fun nearestSegment(
        coords: DoubleArray, lat: Double, lon: Double, maxMetres: Double, heading: Float = -1f,
    ): Int {
        val padLat = maxMetres / METRES_PER_DEGREE
        val padLon = padLat / cos(Math.toRadians(lat)).coerceAtLeast(0.1)
        var best = -1
        var bestDist = maxMetres
        val c = coords
        var i = 0
        var o = 0
        while (o + 3 < c.size) {
            if (lat >= minOf(c[o], c[o + 2]) - padLat && lat <= maxOf(c[o], c[o + 2]) + padLat &&
                lon >= minOf(c[o + 1], c[o + 3]) - padLon && lon <= maxOf(c[o + 1], c[o + 3]) + padLon
            ) {
                var d = distanceToSegment(lat, lon, c[o], c[o + 1], c[o + 2], c[o + 3])
                if (heading >= 0f && d < bestDist) {
                    val along = bearingDegrees(c[o], c[o + 1], c[o + 2], c[o + 3])
                    // Either way along the road: a line is drawn in one direction, driven in both.
                    val off = angleBetween(along, heading.toDouble()).let { minOf(it, 180.0 - it) }
                    if (off > MAX_ALONG_DEGREES) d += CROSSING_PENALTY_METRES
                }
                if (d < bestDist) {
                    bestDist = d
                    best = i
                }
            }
            i++
            o += 4
        }
        return best
    }

    /**
     * Perpendicular distance from a point to the segment between two others, in
     * metres, in a local flat projection: over tens of metres the earth's curvature
     * is far below the fix's own error.
     */
    fun distanceToSegment(
        lat: Double, lon: Double,
        lat1: Double, lon1: Double,
        lat2: Double, lon2: Double,
    ): Double {
        val lonScale = METRES_PER_DEGREE * cos(Math.toRadians(lat))
        val px = (lon - lon1) * lonScale
        val py = (lat - lat1) * METRES_PER_DEGREE
        val vx = (lon2 - lon1) * lonScale
        val vy = (lat2 - lat1) * METRES_PER_DEGREE
        val lenSq = vx * vx + vy * vy
        if (lenSq <= 0.0) return sqrt(px * px + py * py)
        val t = ((px * vx + py * vy) / lenSq).coerceIn(0.0, 1.0)
        val dx = px - t * vx
        val dy = py - t * vy
        return sqrt(dx * dx + dy * dy)
    }
}
