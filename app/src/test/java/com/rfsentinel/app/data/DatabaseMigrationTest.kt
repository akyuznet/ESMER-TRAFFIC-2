package com.rfsentinel.app.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Version 10 to 11: the Bluetooth and WiFi device tables go, the match history and traces stay. Traces are no longer
 * recorded or shown, but their tables are still in the schema, so their rows are checked with plain SQL.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DatabaseMigrationTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration-test.db"
    private val oldTables = listOf("whitelist", "known_devices", "device_details", "trip_devices", "trip_pings")

    @After
    fun tearDown() {
        ctx.deleteDatabase(name)
    }

    /** A version 10 database: the kept tables as Room lays them out, the device tables, a trace and a saved snapshot. */
    private fun version10() {
        ctx.deleteDatabase(name)
        val v11 = Room.databaseBuilder(ctx, AppDatabase::class.java, name).build()
        runBlocking {
            v11.detectionDao().insert(DetectionEntity(mac = "alpr:node/1", label = "Known plate camera ahead", source = "ONLINE",
                rssi = 0, timestamp = 1_000L, category = "ALPR", confidence = 80))
        }
        v11.openHelper.writableDatabase.apply {
            execSQL("INSERT INTO trips (name, startTime, endTime, distanceM, pointCount, deviceCount, flaggedCount, kind) " +
                "VALUES ('Drive', 1000, 2000, 0, 0, 0, 0, 'trace')")
            execSQL("INSERT INTO trips (name, startTime, endTime, distanceM, pointCount, deviceCount, flaggedCount, kind) " +
                "VALUES ('Snapshot', 3000, 3000, 0, 0, 0, 0, 'snapshot')")
        }
        v11.close()
        SQLiteDatabase.openDatabase(ctx.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            oldTables.forEach { db.execSQL("CREATE TABLE $it (id INTEGER PRIMARY KEY NOT NULL, mac TEXT)") }
            db.execSQL("INSERT INTO whitelist (id, mac) VALUES (1, 'AA:BB:CC:00:11:22')")
            db.version = 10
        }
    }

    @Test
    fun theDeviceTablesGoAndMatchesAndTracesStay() {
        version10()
        val db = Room.databaseBuilder(ctx, AppDatabase::class.java, name).addMigrations(AppDatabase.MIGRATION_10_11).build()
        try {
            val sql = db.openHelper.writableDatabase
            assertEquals(11, sql.version)
            val tables = sql.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
            assertTrue(tables.toString(), tables.containsAll(listOf("detections", "trips", "trip_points")))
            oldTables.forEach { assertFalse("$it is dropped", it in tables) }
            runBlocking { assertEquals(1, db.detectionDao().count()) }
            val traces = sql.query("SELECT name FROM trips ORDER BY startTime DESC").use { c ->
                buildList { while (c.moveToNext()) add(c.getString(0)) }
            }
            assertEquals("the saved snapshot goes, the trace stays", listOf("Drive"), traces)
        } finally {
            db.close()
        }
    }
}
