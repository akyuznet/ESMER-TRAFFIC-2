package com.rfsentinel.app.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface DetectionDao {

    @Insert
    suspend fun insert(detection: DetectionEntity): Long

    @Query("SELECT * FROM detections ORDER BY timestamp DESC LIMIT 1000")
    fun recent(): Flow<List<DetectionEntity>>

    /** Match history search: text in the key, label or evidence; one category; since a time. */
    @Query("""SELECT * FROM detections
        WHERE timestamp >= :since AND (:category IS NULL OR category = :category)
          AND (:query = '' OR mac LIKE :like ESCAPE '\' OR label LIKE :like ESCAPE '\' OR evidence LIKE :like ESCAPE '\')
        ORDER BY timestamp DESC LIMIT 1000""")
    fun search(query: String, like: String, category: String?, since: Long): Flow<List<DetectionEntity>>

    /** The categories in the log, for the filter chips. */
    @Query("SELECT DISTINCT category FROM detections")
    suspend fun categories(): List<String>

    @Query("SELECT * FROM detections ORDER BY timestamp DESC")
    suspend fun allForExport(): List<DetectionEntity>

    @Query("SELECT * FROM detections WHERE timestamp >= :since ORDER BY timestamp DESC")
    suspend fun since(since: Long): List<DetectionEntity>

    @Query("SELECT COUNT(*) FROM detections")
    suspend fun count(): Int

    @Query("DELETE FROM detections WHERE timestamp < :before")
    suspend fun prune(before: Long): Int

    @Query("DELETE FROM detections")
    suspend fun clearAll()
}
