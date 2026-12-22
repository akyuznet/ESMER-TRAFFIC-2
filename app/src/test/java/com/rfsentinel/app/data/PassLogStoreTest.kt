package com.rfsentinel.app.data

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.rfsentinel.app.ui.PassLogActivity
import com.rfsentinel.app.util.Prefs
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The passed alerts log on the phone: its settings, newest first, retention pruning, clearing, and what a row says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class PassLogStoreTest {
    private val ctx get() = ApplicationProvider.getApplicationContext<Context>()
    private lateinit var db: AppDatabase
    private val now = 1_800_000_000_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() = db.close()

    private fun row(time: Long, key: String = "cam:$time", type: PassLog.Type = PassLog.Type.SPEED_CAMERA, limit: Int? = 60,
                    source: PassLog.LimitSource? = PassLog.LimitSource.CAMERA, speed: Float? = 66f, road: String? = null) =
        PassedAlertEntity(time = time, type = type.name, limitKmh = limit, limitSource = source?.name, speedKmh = speed,
            lat = -33.8, lon = 151.0, road = road, spotKey = key)

    /** What [PassLog.prune] does, against this test's database. */
    private suspend fun prune() = PassLog.cutoff(now, Prefs.passLogKeepDays(ctx))?.let { db.passedAlertDao().prune(it) } ?: 0

    @Test
    fun offByDefaultAndKeptTwoWeeks() {
        assertFalse(Prefs.passLog(ctx))
        assertEquals(14, Prefs.passLogKeepDays(ctx))
        assertEquals("2 weeks", Prefs.PASS_LOG_KEEP_LABELS[Prefs.PASS_LOG_KEEP_CHOICES.indexOf(Prefs.passLogKeepDays(ctx))])
        assertEquals(listOf("1 day", "1 week", "2 weeks", "1 month", "3 months", "Forever"), Prefs.PASS_LOG_KEEP_LABELS)
        Prefs.setPassLog(ctx, true)
        assertTrue(Prefs.passLog(ctx))
        // A value that isn't one of the choices reads as the default.
        Prefs.setPassLogKeepDays(ctx, 5)
        assertEquals(14, Prefs.passLogKeepDays(ctx))
    }

    @Test
    fun newestFirst() = runBlocking {
        val dao = db.passedAlertDao()
        listOf(2_000L, 3_000L, 1_000L).forEach { dao.insert(row(it)) }
        assertEquals(listOf(3_000L, 2_000L, 1_000L), dao.newestFirst().first().map { it.time })
    }

    @Test
    fun recordsOlderThanTheKeepTimeAreDeleted() = runBlocking {
        val dao = db.passedAlertDao()
        val day = PassLog.DAY_MS
        listOf(now - 40 * day, now - 15 * day, now - 13 * day, now - 2 * day, now - 1_000).forEach { dao.insert(row(it)) }
        // 2 weeks (the default): the 40- and 15-day-old ones go.
        assertEquals(2, prune())
        assertEquals(listOf(now - 1_000, now - 2 * day, now - 13 * day), dao.all().map { it.time })
        // 1 day.
        Prefs.setPassLogKeepDays(ctx, 1)
        assertEquals(2, prune())
        assertEquals(listOf(now - 1_000), dao.all().map { it.time })
        // Forever: nothing goes.
        dao.insert(row(now - 400 * day))
        Prefs.setPassLogKeepDays(ctx, 0)
        assertEquals(0, prune())
        assertEquals(2, dao.count())
    }

    @Test
    fun clearDeletesEverything() = runBlocking {
        val dao = db.passedAlertDao()
        dao.insert(row(1_000)); dao.insert(row(2_000))
        dao.clearAll()
        assertEquals(0, dao.count())
    }

    @Test
    fun whatARowSays() {
        val over = PassLogActivity.text(row(1, limit = 60, speed = 66.6f), miles = false)
        assertEquals("Speed camera · 7 km/h over", over.title)
        assertEquals("Limit 60 km/h (camera) · you 67 km/h", over.detail)
        assertTrue(over.over)

        val under = PassLogActivity.text(row(1, type = PassLog.Type.WAZE_POLICE, limit = 80, source = PassLog.LimitSource.HELD,
            speed = 70f), miles = false)
        assertEquals("Waze police · 10 km/h under", under.title)
        assertEquals("Limit 80 km/h (road, held) · you 70 km/h", under.detail)
        assertFalse(under.over)

        val at = PassLogActivity.text(row(1, type = PassLog.Type.RED_LIGHT_CAMERA, limit = 50, source = PassLog.LimitSource.ROAD,
            speed = 50.3f), miles = false)
        assertEquals("Red-light camera · at the limit", at.title)

        val unknown = PassLogActivity.text(row(1, type = PassLog.Type.WAZE_MOBILE_CAMERA, limit = null, source = null, speed = 40f), miles = false)
        assertEquals("Waze mobile speed camera", unknown.title)
        assertEquals("Limit not known · you 40 km/h", unknown.detail)

        // Miles: the limit as its sign shows it (100 km/h is a 60 mph sign), the speed in mph.
        val miles = PassLogActivity.text(row(1, limit = 100, source = PassLog.LimitSource.ROAD, speed = 112f), miles = true)
        assertEquals("Speed camera · 10 mph over", miles.title)
        assertEquals("Limit 60 mph (road) · you 70 mph", miles.detail)

        val school = PassLogActivity.text(row(1, limit = 40, source = PassLog.LimitSource.SCHOOL_ZONE, speed = null), miles = false)
        assertEquals("Limit 40 km/h (school zone) · speed not known", school.detail)
    }
}
