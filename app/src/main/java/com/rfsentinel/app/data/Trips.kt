package com.rfsentinel.app.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/** A recorded trace: your GPS path. [deviceCount], [flaggedCount] and [kind] are columns kept from older versions (always 0, 0, trace). */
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
    val recording: Boolean get() = endTime == null

    companion object {
        const val KIND_TRACE = "trace"
    }
}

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

@Dao
interface TripDao {
    @Insert
    suspend fun insertTrip(trip: TripEntity): Long

    @Query("UPDATE trips SET endTime = :end, distanceM = :distance, pointCount = :points WHERE id = :id")
    suspend fun updateStats(id: Long, end: Long?, distance: Double, points: Int)

    @Query("UPDATE trips SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("SELECT * FROM trips ORDER BY startTime DESC")
    fun allFlow(): Flow<List<TripEntity>>

    @Query("SELECT * FROM trips WHERE id = :id")
    suspend fun get(id: Long): TripEntity?

    /** A trip left "recording" by a crash / force-stop. */
    @Query("SELECT * FROM trips WHERE endTime IS NULL ORDER BY startTime DESC LIMIT 1")
    suspend fun openTrip(): TripEntity?

    @Query("DELETE FROM trips WHERE id = :id")
    suspend fun delete(id: Long)

    @Insert
    suspend fun insertPoints(points: List<TripPointEntity>)

    @Query("SELECT * FROM trip_points WHERE tripId = :tripId ORDER BY time")
    suspend fun points(tripId: Long): List<TripPointEntity>
}
