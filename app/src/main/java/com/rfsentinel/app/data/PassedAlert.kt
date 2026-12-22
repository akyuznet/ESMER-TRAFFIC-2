package com.rfsentinel.app.data

import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

/**
 * One spot you drove past (Settings > Passed alerts log): a speed or red-light camera, a Waze police report or a Waze
 * mobile speed camera that had warned, recorded where you were closest to it ([com.rfsentinel.app.limits.PassWatch]).
 * Kept on this phone only; [PassLog] has the types, the limit choice and the retention. Added in database version 12.
 */
@Entity(tableName = "passed_alerts", indices = [Index("time")])
data class PassedAlertEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    /** When you were closest to it (epoch ms). */
    val time: Long,
    /** A [PassLog.Type] name. */
    val type: String,
    /** The enforced limit there in km/h: the camera's own when known, else the road's; null when none was known. */
    val limitKmh: Int?,
    /** Where [limitKmh] came from: a [PassLog.LimitSource] name; null with no limit. */
    val limitSource: String?,
    /** Your GPS speed there in km/h; null when the fix had none. */
    val speedKmh: Float?,
    /** Where the spot is (the camera, or the Waze report). */
    val lat: Double,
    val lon: Double,
    /** The road's name, when known (the Waze report's street, or the road you were guided on). */
    val road: String?,
    /** What it was: "alpr:<id>" for a camera, "waze:<id>" for a Waze report (the map opens on a report still current). */
    val spotKey: String
)

@Dao
interface PassedAlertDao {
    @Insert
    suspend fun insert(row: PassedAlertEntity): Long

    /** Newest first. */
    @Query("SELECT * FROM passed_alerts ORDER BY time DESC")
    fun newestFirst(): Flow<List<PassedAlertEntity>>

    @Query("SELECT * FROM passed_alerts ORDER BY time DESC")
    suspend fun all(): List<PassedAlertEntity>

    @Query("SELECT COUNT(*) FROM passed_alerts")
    suspend fun count(): Int

    /** Deletes the records from before [before] (epoch ms); returns how many went. */
    @Query("DELETE FROM passed_alerts WHERE time < :before")
    suspend fun prune(before: Long): Int

    @Query("DELETE FROM passed_alerts")
    suspend fun clearAll()
}
