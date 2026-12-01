package com.rfsentinel.app.limits

import android.content.Context
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Every posted speed limit in NSW, from Transport for NSW's own speed zone data,
 * built into the app so NSW needs no connection at all.
 *
 * The file is ESMERTRAFFIC's (its `tools/NswSpeedZones.java`): every road in the state cut into
 * 0.05 degree tiles ([RoadLimits.TILE]), each road kept in every tile
 * it passes near, so a lookup reads the one tile the car is in. It is stored
 * uncompressed in the APK and mapped straight from it - nothing is unpacked or
 * copied, and only the tiles driven through are ever read into memory.
 *
 * Holds the limit for all vehicles at all times. School zones come separately,
 * with their hours and term dates, from [SchoolZones].
 */
class NswSpeedLimits(private val data: ByteBuffer) {

    private val keys: LongArray
    private val offsets: IntArray
    private val dataStart: Int

    private class Tile(val coords: DoubleArray, val limits: IntArray)

    private val cache = object : LinkedHashMap<Long, Tile>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, Tile>?) = size > CACHED_TILES
    }

    init {
        val magic = ByteArray(4).also { for (i in 0 until 4) it[i] = data.get(i) }
        if (String(magic, Charsets.US_ASCII) != MAGIC) throw IOException("Not a speed limit file")
        if (data.getInt(4) != VERSION) throw IOException("Speed limit file version ${data.getInt(4)}")
        if (data.getInt(8) != Math.round(RoadLimits.TILE * 1e5).toInt()) throw IOException("Tile size differs")
        val count = data.getInt(12)
        keys = LongArray(count)
        offsets = IntArray(count)
        var p = HEADER_BYTES
        for (i in 0 until count) {
            keys[i] = data.getLong(p)
            offsets[i] = data.getInt(p + 8)
            p += INDEX_ENTRY_BYTES
        }
        dataStart = p
    }

    val tileCount: Int get() = keys.size

    /** Whether the file has roads in this tile - that is, it is in NSW. */
    fun covers(key: Long): Boolean = keys.binarySearch(key) >= 0

    /**
     * The limit of the nearest road within [maxMetres], or null when there is
     * none - off the road, or outside NSW. [heading], the direction of travel or
     * -1, keeps a side street from being taken for the road at a junction.
     */
    fun limitAt(lat: Double, lon: Double, maxMetres: Double = SNAP_METRES, heading: Float = -1f): Int? {
        val tile = tile(RoadLimits.key(lat, lon)) ?: return null
        val i = LimitGeo.nearestSegment(tile.coords, lat, lon, maxMetres, heading)
        return if (i < 0) null else tile.limits[i]
    }

    private fun tile(key: Long): Tile? {
        synchronized(cache) { cache[key]?.let { return it } }
        val index = keys.binarySearch(key)
        if (index < 0) return null
        val tile = decode(dataStart + offsets[index])
        synchronized(cache) { cache[key] = tile }
        return tile
    }

    /** A tile's runs, as flat segments. */
    private fun decode(start: Int): Tile {
        val runs = data.getInt(start)
        // First pass: how many segments, so the arrays are sized once.
        var p = start + 4
        var segments = 0
        repeat(runs) {
            val points = data.getShort(p + 1).toInt() and 0xFFFF
            segments += points - 1
            p += RUN_HEADER_BYTES + (points - 1) * DELTA_BYTES
        }
        val coords = DoubleArray(segments * 4)
        val limits = IntArray(segments)
        p = start + 4
        var s = 0
        repeat(runs) {
            val limit = data.get(p).toInt() and 0xFF
            val points = data.getShort(p + 1).toInt() and 0xFFFF
            var lat = data.getInt(p + 3)
            var lon = data.getInt(p + 7)
            p += RUN_HEADER_BYTES
            for (k in 1 until points) {
                val nextLat = lat + data.getShort(p)
                val nextLon = lon + data.getShort(p + 2)
                p += DELTA_BYTES
                coords[s * 4] = lat / 1e5
                coords[s * 4 + 1] = lon / 1e5
                coords[s * 4 + 2] = nextLat / 1e5
                coords[s * 4 + 3] = nextLon / 1e5
                limits[s] = limit
                s++
                lat = nextLat
                lon = nextLon
            }
        }
        return Tile(coords, limits)
    }

    companion object {
        const val ASSET = "speed_limits_nsw.bin"
        private const val MAGIC = "ETSL"
        private const val VERSION = 1
        private const val HEADER_BYTES = 16
        private const val INDEX_ENTRY_BYTES = 16

        /** Limit byte, point count, first point. */
        private const val RUN_HEADER_BYTES = 11
        private const val DELTA_BYTES = 4
        private const val SNAP_METRES = 30.0

        /** The car's tile and the ones round it, as it moves through them. */
        private const val CACHED_TILES = 12

        /**
         * Maps the file out of the APK. It must be stored uncompressed there -
         * `noCompress` in the build - for a file descriptor onto it to exist.
         */
        fun open(context: Context): NswSpeedLimits =
            context.assets.openFd(ASSET).use { fd ->
                FileInputStream(fd.fileDescriptor).use { stream ->
                    NswSpeedLimits(stream.channel.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.length))
                }
            }
    }
}
