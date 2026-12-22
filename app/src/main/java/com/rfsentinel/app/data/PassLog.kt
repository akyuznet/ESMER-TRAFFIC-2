package com.rfsentinel.app.data

import android.content.Context
import com.rfsentinel.app.alpr.UpcomingAlerts
import com.rfsentinel.app.limits.RoadLimits
import com.rfsentinel.app.util.Prefs
import kotlin.math.roundToInt

/**
 * The passed alerts log (Settings > Passed alerts log): what a record is, which limit it keeps, and how long records
 * are kept. Records go into [PassedAlertEntity] rows on this phone only; nothing is sent anywhere.
 */
object PassLog {

    /** What was passed. */
    enum class Type(val label: String) {
        SPEED_CAMERA("Speed camera"),
        /** A mobile speed camera from a camera list. None of the lists the app reads has them today (the built-in ones leave them out). */
        MOBILE_SPEED_CAMERA("Mobile speed camera"),
        RED_LIGHT_CAMERA("Red-light camera"),
        WAZE_POLICE("Waze police"),
        WAZE_MOBILE_CAMERA("Waze mobile speed camera");

        companion object {
            fun parse(name: String?): Type? = entries.firstOrNull { it.name == name }
        }
    }

    /** Where a record's limit came from. */
    enum class LimitSource {
        /** The camera's own mapped limit. */
        CAMERA,
        /** The road's posted limit found there. */
        ROAD,
        /** A school zone's limit, in force then. */
        SCHOOL_ZONE,
        /** None was found there: the last road limit known, held (as the map's faded sign shows). */
        HELD;

        companion object {
            fun parse(name: String?): LimitSource? = entries.firstOrNull { it.name == name }
        }
    }

    /** The type a spot is logged as, or null for spots that aren't logged (school zones; plate readers and other Waze reports have no [UpcomingAlerts.Close]). */
    fun typeOf(close: UpcomingAlerts.Close?): Type? = when (close?.source) {
        UpcomingAlerts.Close.Source.SPEED_CAMERA -> Type.SPEED_CAMERA
        UpcomingAlerts.Close.Source.RED_LIGHT_CAMERA -> Type.RED_LIGHT_CAMERA
        UpcomingAlerts.Close.Source.WAZE_POLICE ->
            if (close.what == UpcomingAlerts.Close.WAZE_MOBILE_CAMERA) Type.WAZE_MOBILE_CAMERA else Type.WAZE_POLICE
        UpcomingAlerts.Close.Source.SCHOOL_ZONE, null -> null
    }

    data class Limit(val kmh: Int, val source: LimitSource)

    /**
     * The limit a record keeps: the camera's own [cameraKmh] when known, else the road's [road] limit from
     * [RoadLimits.current] (a school zone's when in force, or a held one, marked so); null when neither is known.
     */
    fun chooseLimit(cameraKmh: Int?, road: RoadLimits.Limit?): Limit? = when {
        cameraKmh != null && cameraKmh > 0 -> Limit(cameraKmh, LimitSource.CAMERA)
        road != null && road.kmh > 0 -> Limit(road.kmh, when {
            road.held -> LimitSource.HELD
            road.school -> LimitSource.SCHOOL_ZONE
            else -> LimitSource.ROAD
        })
        else -> null
    }

    /** How far over the limit you were, in km/h (negative: under it); null when the speed or the limit isn't known. */
    fun overByKmh(speedKmh: Float?, limitKmh: Int?): Int? =
        if (speedKmh == null || limitKmh == null) null else speedKmh.roundToInt() - limitKmh

    const val DAY_MS = 24L * 60 * 60 * 1000

    /** Records from before this time go, for a keep time of [keepDays] days; null keeps them forever (0). */
    fun cutoff(now: Long, keepDays: Int): Long? = if (keepDays <= 0) null else now - keepDays * DAY_MS

    /** Adds [row], then deletes what is older than the keep time. Call off the main thread. */
    suspend fun record(context: Context, row: PassedAlertEntity, now: Long = System.currentTimeMillis()) {
        AppDatabase.getInstance(context).passedAlertDao().insert(row)
        prune(context, now)
    }

    /** Deletes the records older than Settings > Passed alerts log > Keep records for; returns how many went. */
    suspend fun prune(context: Context, now: Long = System.currentTimeMillis()): Int {
        val before = cutoff(now, Prefs.passLogKeepDays(context)) ?: return 0
        return AppDatabase.getInstance(context).passedAlertDao().prune(before)
    }
}
