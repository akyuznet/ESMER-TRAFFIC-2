package com.rfsentinel.app.service

import android.content.Context
import android.location.Location
import com.rfsentinel.app.data.AppDatabase
import com.rfsentinel.app.data.TripEntity
import com.rfsentinel.app.data.TripPointEntity
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Records a trace ("trip"): your GPS path. Lives inside ScanForegroundService
 * so it keeps recording with the screen off. Buffers in memory and flushes to
 * Room every ~30 s, so a crash loses at most that much.
 */
object TripRecorder {

    /** Minimum movement / time between recorded trace points. */
    private const val MIN_POINT_DISTANCE_M = 10.0
    private const val MIN_POINT_INTERVAL_MS = 30_000L
    /** Ignore fixes worse than this (indoor network fixes jump around). */
    private const val MAX_ACCURACY_M = 60f

    data class LivePoint(val time: Long, val lat: Double, val lon: Double)

    @Volatile var activeTripId: Long? = null
        private set
    @Volatile var startedAt = 0L
        private set
    @Volatile var distanceM = 0.0
        private set

    val isRecording get() = activeTripId != null

    private val points = mutableListOf<LivePoint>()          // whole trace (for the live map)
    private val pendingPoints = mutableListOf<TripPointEntity>()
    /** One database write at a time: a flush still writing when the trip is stopped must not reopen or zero it. */
    private val writing = Mutex()

    @Synchronized
    fun livePoints(): List<LivePoint> = points.toList()

    /** The latest trace point, without copying the whole trace. */
    @Synchronized
    fun lastPoint(): LivePoint? = points.lastOrNull()

    /** Starts a new trip. Returns its id. */
    suspend fun start(context: Context, name: String? = null): Long = writing.withLock { // two callers at once: one trip
        activeTripId?.let { return it }
        val now = System.currentTimeMillis()
        val label = name ?: ("Trace " + SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(now)))
        val dao = AppDatabase.getInstance(context).tripDao()
        val id = dao.insertTrip(TripEntity(name = label, startTime = now))
        synchronized(this) {
            points.clear(); pendingPoints.clear()
            distanceM = 0.0
            startedAt = now
            activeTripId = id
        }
        id
    }

    /** What's left to write for a trip that was just stopped (see [detach]). */
    class Final internal constructor(
        val id: Long,
        val points: List<TripPointEntity>,
        val distanceM: Double,
        val totalPoints: Int
    )

    /**
     * Stops recording immediately and hands back everything not yet written.
     * Synchronous, so a scan restarted right after sees no active trip and can
     * start a new one; write the result with [persist].
     */
    fun detach(): Final? = synchronized(this) {
        val id = activeTripId ?: return null
        Final(id, pendingPoints.toList(), distanceM, points.size).also {
            // Drop the live trace too: the process often outlives the scan (and a swiped-away
            // app), and the live map would keep drawing the old route.
            points.clear(); pendingPoints.clear()
            distanceM = 0.0
            activeTripId = null
        }
    }

    /** Writes a detached trip and closes it; deletes it if nothing was recorded. */
    suspend fun persist(context: Context, f: Final) = writing.withLock {
        val dao = AppDatabase.getInstance(context).tripDao()
        if (f.points.isNotEmpty()) dao.insertPoints(f.points)
        dao.updateStats(f.id, System.currentTimeMillis(), f.distanceM, f.totalPoints)
        // An empty trip (no GPS fix at all) isn't worth keeping.
        val trip = dao.get(f.id)
        if (trip != null && trip.pointCount == 0) { dao.delete(f.id); SdrTrack.delete(f.id) }
    }

    /** Stops recording and writes the final state. */
    suspend fun stop(context: Context) {
        detach()?.let { persist(context, it) }
    }

    /** Called for every location fix while recording. */
    fun onLocation(loc: Location) {
        val id = activeTripId ?: return
        if (loc.hasAccuracy() && loc.accuracy > MAX_ACCURACY_M) return
        synchronized(this) {
            val last = points.lastOrNull()
            val moved = last?.let { DeviceRegistry.metersBetween(it.lat, it.lon, loc.latitude, loc.longitude) } ?: Double.MAX_VALUE
            if (last != null && moved < MIN_POINT_DISTANCE_M && loc.time - last.time < MIN_POINT_INTERVAL_MS) return
            if (last != null) distanceM += moved
            points += LivePoint(loc.time, loc.latitude, loc.longitude)
            pendingPoints += TripPointEntity(
                tripId = id, time = loc.time, lat = loc.latitude, lon = loc.longitude,
                accuracyM = if (loc.hasAccuracy()) loc.accuracy else null,
                speedMs = if (loc.hasSpeed()) loc.speed else null
            )
        }
    }

    /** Writes buffered points and the trip's running totals. */
    suspend fun flush(context: Context, closing: Boolean = false) = writing.withLock {
        val id: Long
        val newPoints: List<TripPointEntity>
        val totalPoints: Int
        val distance: Double
        synchronized(this) {
            id = activeTripId ?: return@withLock
            newPoints = pendingPoints.toList(); pendingPoints.clear()
            totalPoints = points.size
            distance = distanceM
        }
        val db = AppDatabase.getInstance(context)
        val dao = db.tripDao()
        try {
            // One transaction: after a failure nothing was written, so all of it can go back without duplicates.
            db.withTransaction {
                if (newPoints.isNotEmpty()) dao.insertPoints(newPoints)
            }
        } catch (e: Exception) {
            synchronized(this) {
                if (activeTripId == id) pendingPoints.addAll(0, newPoints)
            }
            throw e
        }
        // Stopped while writing: the trip's final totals come from persist (which waits for this), not from here.
        if (activeTripId != id) return@withLock
        dao.updateStats(id, if (closing) System.currentTimeMillis() else null, distance, totalPoints)
    }

    /** Closes a trip left open by a crash or force-stop (called at app start). */
    suspend fun closeStale(context: Context) {
        if (isRecording) return
        val dao = AppDatabase.getInstance(context).tripDao()
        val open = dao.openTrip() ?: return
        val pts = dao.points(open.id)
        val end = pts.lastOrNull()?.time ?: open.startTime
        var dist = 0.0
        pts.zipWithNext { a, b -> dist += DeviceRegistry.metersBetween(a.lat, a.lon, b.lat, b.lon) }
        dao.updateStats(open.id, end, dist, pts.size)
    }
}
