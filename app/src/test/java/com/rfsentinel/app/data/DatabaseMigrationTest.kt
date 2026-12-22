package com.rfsentinel.app.data

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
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
 * Version 10 to 11: the Bluetooth and WiFi device tables go. Version 11 to 12: the match history (detections) goes and
 * the passed alerts log's table comes. The trace tables stay through both; they are no longer recorded or shown, but
 * are still in the schema, so their rows are checked with plain SQL.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class DatabaseMigrationTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private val name = "migration-test.db"
    private val deviceTables = listOf("whitelist", "known_devices", "device_details", "trip_devices", "trip_pings")

    @After
    fun tearDown() {
        ctx.deleteDatabase(name)
    }

    /**
     * An old database: the trace tables as Room lays them out, a trace (and at [version] 10 a saved snapshot and the device
     * tables), and the match history with one match. The current schema is built by Room, then taken back by hand.
     */
    private fun old(version: Int) {
        ctx.deleteDatabase(name)
        val current = Room.databaseBuilder(ctx, AppDatabase::class.java, name).build()
        current.openHelper.writableDatabase.apply {
            execSQL("INSERT INTO trips (name, startTime, endTime, distanceM, pointCount, deviceCount, flaggedCount, kind) " +
                "VALUES ('Drive', 1000, 2000, 0, 0, 0, 0, 'trace')")
            if (version == 10) execSQL("INSERT INTO trips (name, startTime, endTime, distanceM, pointCount, deviceCount, flaggedCount, kind) " +
                "VALUES ('Snapshot', 3000, 3000, 0, 0, 0, 0, 'snapshot')")
        }
        current.close()
        SQLiteDatabase.openDatabase(ctx.getDatabasePath(name).path, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("DROP INDEX IF EXISTS index_passed_alerts_time")
            db.execSQL("DROP TABLE passed_alerts")
            // The match history as version 11 had it.
            db.execSQL("CREATE TABLE IF NOT EXISTS `detections` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `mac` TEXT NOT NULL, " +
                "`label` TEXT NOT NULL, `category` TEXT NOT NULL, `confidence` INTEGER NOT NULL, `rssi` INTEGER NOT NULL, " +
                "`timestamp` INTEGER NOT NULL, `source` TEXT NOT NULL, `radio` TEXT, `heardBy` TEXT)")
            db.execSQL("INSERT INTO detections (mac, label, category, confidence, rssi, timestamp, source) " +
                "VALUES ('alpr:node/1', 'Known plate camera ahead', 'ALPR', 80, 0, 1000, 'ONLINE')")
            if (version == 10) {
                deviceTables.forEach { db.execSQL("CREATE TABLE $it (id INTEGER PRIMARY KEY NOT NULL, mac TEXT)") }
                db.execSQL("INSERT INTO whitelist (id, mac) VALUES (1, 'AA:BB:CC:00:11:22')")
            }
            db.version = version
        }
    }

    private fun open() = Room.databaseBuilder(ctx, AppDatabase::class.java, name)
        .addMigrations(AppDatabase.MIGRATION_10_11, AppDatabase.MIGRATION_11_12).build()

    private fun AppDatabase.tables() = openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'table'").use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    private fun AppDatabase.traces() = openHelper.writableDatabase.query("SELECT name FROM trips ORDER BY startTime DESC").use { c ->
        buildList { while (c.moveToNext()) add(c.getString(0)) }
    }

    @Test
    fun version11To12DropsTheMatchHistoryAddsThePassedAlertsLogAndKeepsTraces() {
        old(11)
        val db = open()
        try {
            assertEquals(12, db.openHelper.writableDatabase.version)
            val tables = db.tables()
            assertFalse("the match history is gone: $tables", "detections" in tables)
            assertTrue(tables.toString(), tables.containsAll(listOf("passed_alerts", "trips", "trip_points")))
            assertEquals("traces untouched", listOf("Drive"), db.traces())
            val indexes = db.openHelper.writableDatabase.query("SELECT name FROM sqlite_master WHERE type = 'index' AND tbl_name = 'passed_alerts'")
                .use { c -> buildList { while (c.moveToNext()) add(c.getString(0)) } }
            assertTrue(indexes.toString(), "index_passed_alerts_time" in indexes)
            // Room accepted the migrated table as its own: the log reads and writes.
            runBlocking {
                val dao = db.passedAlertDao()
                assertEquals(0, dao.count())
                dao.insert(PassedAlertEntity(time = 5_000L, type = PassLog.Type.SPEED_CAMERA.name, limitKmh = 60,
                    limitSource = PassLog.LimitSource.CAMERA.name, speedKmh = 63f, lat = -33.8, lon = 151.0, road = null, spotKey = "cam:1"))
                assertEquals(1, dao.count())
                assertEquals(63f, dao.newestFirst().first().single().speedKmh!!, 0.01f)
            }
        } finally {
            db.close()
        }
    }

    @Test
    fun version10To12DropsDevicesAndHistoryAndKeepsTraces() {
        old(10)
        val db = open()
        try {
            assertEquals(12, db.openHelper.writableDatabase.version)
            val tables = db.tables()
            deviceTables.forEach { assertFalse("$it is dropped", it in tables) }
            assertFalse("detections" in tables)
            assertTrue(tables.toString(), tables.containsAll(listOf("passed_alerts", "trips", "trip_points")))
            assertEquals("the saved snapshot goes, the trace stays", listOf("Drive"), db.traces())
            runBlocking { assertEquals(0, db.passedAlertDao().count()) }
        } finally {
            db.close()
        }
    }
}
