package com.rfsentinel.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * The tables of the recorded traces (GPS paths) older versions made. Traces are no longer recorded, shown or
 * exported, so nothing reads or writes these; they stay in the database's schema only so it keeps its version
 * (dropping them takes a migration to a new version). Traces already recorded stay in them until then.
 *
 * [deviceCount], [flaggedCount] and [kind] are columns kept from older versions (always 0, 0, trace).
 */
@Entity(tableName = "trips")
data class TripEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val name: String,
    val startTime: Long,
    val endTime: Long? = null,
    val distanceM: Double = 0.0,
    val pointCount: Int = 0,
    val deviceCount: Int = 0,
    val flaggedCount: Int = 0,
    @ColumnInfo(defaultValue = KIND_TRACE) val kind: String = KIND_TRACE
) {
    companion object {
        const val KIND_TRACE = "trace"
    }
}

/** A point of an old trace ([TripEntity]): see there. */
@Entity(
    tableName = "trip_points",
    foreignKeys = [ForeignKey(entity = TripEntity::class, parentColumns = ["id"], childColumns = ["tripId"], onDelete = ForeignKey.CASCADE)],
    indices = [Index("tripId")]
)
data class TripPointEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val tripId: Long,
    val time: Long,
    val lat: Double,
    val lon: Double,
    val accuracyM: Float? = null,
    val speedMs: Float? = null
)
