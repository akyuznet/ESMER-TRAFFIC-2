package com.rfsentinel.app.car

import android.app.Application
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.PlaceListMapTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.testing.TestCarContext
import androidx.car.app.testing.TestScreenManager
import androidx.test.core.app.ApplicationProvider
import com.rfsentinel.app.alpr.AlprStore
import com.rfsentinel.app.alpr.KnownCamera
import com.rfsentinel.app.alpr.KnownCameras
import com.rfsentinel.app.data.AlertLog
import com.rfsentinel.app.detect.Category
import com.rfsentinel.app.detect.CellAnalyzer
import com.rfsentinel.app.detect.Hit
import com.rfsentinel.app.receiver.AlertActionReceiver
import com.rfsentinel.app.service.CellTowerStore
import com.rfsentinel.app.service.ScanForegroundService
import com.rfsentinel.app.util.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * The reworked Android Auto screens: home rows and limits, recent alerts, cell towers,
 * more, screen depth, change-only refreshes, alert buttons and robustness with no
 * data or a lot of it. Every test fails if any screen fell back to its error page.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarReworkTest {

    private lateinit var car: TestCarContext

    @Before
    fun setUp() {
        car = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        SafeScreen.lastError = null
        AlertLog.resetForTest()
        ScanForegroundService.isRunning = true
    }

    @After
    fun tearDown() {
        ScanForegroundService.isRunning = false
        ScanForegroundService.setLastFixForTest(null)
        AlprStore.setForTest(emptyList())
        Prefs.setAlertsSnoozedUntil(car, 0L)
        assertNull("a car screen failed to render", SafeScreen.lastError)
    }

    private val done = object : OnDoneCallback {}
    private fun click(row: Row) = row.onClickDelegate!!.sendClick(done)
    private fun rows(t: Template) = (t as ListTemplate).singleList!!.items.map { it as Row }
    private fun screens(c: TestCarContext = car) = c.getCarService(TestScreenManager::class.java)
    private fun fix(lat: Double, lon: Double, bearing: Float? = null, speed: Float? = null) =
        ScanForegroundService.setLastFixForTest(android.location.Location("test").apply {
            latitude = lat; longitude = lon
            bearing?.let { this.bearing = it }
            speed?.let { this.speed = it }
        })

    @Test
    fun homeShowsNextCameraAheadAndKeepsMoreWithinTheRowLimit() {
        AlprStore.setForTest(listOf(
            KnownCamera("node/9", 10.504, -20.5, null, "Example DOT", null, KnownCamera.Kind.SPEED, 50)
        ))
        fix(10.5, -20.5, bearing = 0f, speed = 15f) // driving north, the camera ~440 m ahead
        val r = rows(HomeScreen(car).onGetTemplate())
        assertTrue(r.size <= CarUi.listLimit(car))
        assertEquals("Speed camera (50 km/h) ahead", r[1].title.toString())
        assertTrue(r[1].texts[0].toString().startsWith("440 m"))
        assertEquals("More", r.last().title.toString())
        click(r[1])
        assertTrue(screens().top is PlaceFocusScreen)
    }

    @Test
    fun cameraAheadFollowsTheHeading() {
        val cams = listOf(
            KnownCamera("node/n", 10.505, -20.5, null, null, null),
            KnownCamera("node/s", 10.4975, -20.5, null, null, null)
        )
        assertEquals("node/n", KnownCameras.ahead(cams, 10.5, -20.5, 0f)!!.first.osmId)
        assertEquals("node/s", KnownCameras.ahead(cams, 10.5, -20.5, 180f)!!.first.osmId)
        assertEquals("node/s", KnownCameras.ahead(cams, 10.5, -20.5, null)!!.first.osmId) // parked: nearest (~280 m)
        assertNull(KnownCameras.ahead(cams, 10.5, -20.5, 90f))                            // nothing to the east
        assertNull(KnownCameras.ahead(cams, 10.5, -20.5, 180f) { it.osmId == "node/s" })  // silenced
        assertEquals(90.0, KnownCameras.bearingTo(0.0, 0.0, 0.0, 1.0), 0.01)
    }

    @Test
    fun cameraViewTogglesItsAlerts() {
        val cam = KnownCamera("node/7", 10.503, -20.5, "Flock Safety", null, null)
        fix(10.5, -20.5)
        val screen = PlaceFocusScreen.forCamera(car, cam)
        val row = (screen.onGetTemplate() as PlaceListMapTemplate).itemList!!.items.single() as Row
        click(row)
        assertTrue(com.rfsentinel.app.alpr.IgnoredCameras.contains(car, "node/7"))
        val again = (screen.onGetTemplate() as PlaceListMapTemplate).itemList!!.items.single() as Row
        assertTrue(again.texts[0].toString().contains("Alerts off"))
        click(again)
        assertFalse(com.rfsentinel.app.alpr.IgnoredCameras.contains(car, "node/7"))
    }

    @Test
    fun recentAlertsListNewestFirstAndOpenTheirPlace() {
        AlertLog.add(car, "waze:r1", null, Hit(Category.POLICE_REPORT, "Police reported", 85, "Waze report", "test"),
            null, following = false, lat = 10.51, lon = -20.5)
        AlertLog.add(car, "alpr:node/1", null, Hit(Category.ALPR, "Known plate camera ahead", 80, "Plate reader, ~200 m away", "test"),
            null, following = false, lat = 10.503, lon = -20.5)
        val r = rows(RecentAlertsScreen(car).onGetTemplate())
        assertEquals(listOf("Known plate camera ahead", "Police reported"), r.map { it.title.toString() })

        click(r[1])
        assertTrue(screens().top is PlaceFocusScreen)
    }

    @Test
    fun alertLogKeepsNewestFirstWithoutDuplicates() {
        val hit = Hit(Category.ALPR, "Known plate camera ahead", 90, "x", "test")
        repeat(50) { i -> AlertLog.add(car, "K$i", null, hit, null, false, null, null, now = 1_000L + i) }
        AlertLog.add(car, "K3", null, hit, null, true, null, null, now = 9_999L)
        val all = AlertLog.recent(car)
        assertEquals(AlertLog.MAX, all.size)
        assertEquals("K3", all[0].key)
        assertEquals(1, all.count { it.key == "K3" })
        assertTrue(all[0].following)
    }

    @Test
    fun cellsAndMoreScreensBuild() {
        assertEquals(1, rows(CellsScreen(car).onGetTemplate()).size) // status row only
        val serving = CellAnalyzer.Cell(CellAnalyzer.Rat.LTE, true, "001", "01", 100, 12345L, -95, operator = "Test Net")
        val neighbour = CellAnalyzer.Cell(CellAnalyzer.Rat.LTE, false, null, null, null, null, -110, pci = 7)
        CellTowerStore.record(car, listOf(serving, neighbour), null)
        val c = rows(CellsScreen(car).onGetTemplate())
        assertEquals(3, c.size)
        assertTrue(c[1].title.toString().endsWith("serving"))
        assertTrue(CellsScreen.summary()!!.contains("1 neighbour"))
        // With cells known and no camera ahead, home lists them too - unless the cell network features are off.
        assertEquals(Prefs.CELL_NETWORK, rows(HomeScreen(car).onGetTemplate()).any { it.title.toString() == "Cell towers" })
        CellTowerStore.forget(car)

        val more = rows(MoreScreen(car).onGetTemplate())
        assertTrue(more.size <= CarUi.listLimit(car))
        assertEquals("Snooze alerts 30 min", more[0].title.toString())
        assertEquals(Prefs.CELL_NETWORK, more.any { it.title.toString() == "Cell towers" })
    }

    @Test
    fun snoozeSilencesAlertsAndResumes() {
        val screen = MoreScreen(car)
        click(rows(screen.onGetTemplate())[0])
        val now = System.currentTimeMillis()
        assertTrue(Prefs.alertsSilenced(car))
        assertFalse(Prefs.alertsMuted(car)) // a snooze, not the mute switch
        assertTrue(Prefs.alertsSilenced(car, now + 29 * 60_000L))
        assertFalse(Prefs.alertsSilenced(car, now + 31 * 60_000L))
        val r = rows(screen.onGetTemplate())
        assertEquals("Resume alert sound", r[0].title.toString())
        assertTrue(rows(HomeScreen(car).onGetTemplate())[0].texts[0].toString().contains("snoozed"))
        click(r[0])
        assertFalse(Prefs.alertsSilenced(car))
    }

    @Test
    fun snoozeFollowsTheLengthSetUnderAlerts() {
        assertEquals(30, Prefs.snoozeMinutes(car)) // as before
        Prefs.setSnoozeMinutes(car, 10)
        try {
            assertEquals("Snooze alerts 10 min", rows(MoreScreen(car).onGetTemplate())[0].title.toString())
            val now = System.currentTimeMillis()
            AlertActionReceiver.snooze(car, now)
            assertTrue(Prefs.alertsSilenced(car, now + 9 * 60_000L))
            assertFalse(Prefs.alertsSilenced(car, now + 11 * 60_000L))
            AlertActionReceiver.snooze(car, now, minutes = 60) // the speaker's long-press lengths
            assertTrue(Prefs.alertsSilenced(car, now + 59 * 60_000L))
            Prefs.setSnoozeMinutes(car, 7) // not a choice: back to the default
            assertEquals(30, Prefs.snoozeMinutes(car))
        } finally {
            Prefs.setSnoozeMinutes(car, 30)
        }
    }

    @Test
    fun deepestPathsStayWithinTheFiveScreenLimit() {
        // Home > the cameras map > a camera: the car-drawn map path (+ live map = 4).
        AlprStore.setForTest(listOf(KnownCamera("node/1", 10.503, -20.5, "Flock Safety", null, null)))
        fix(10.5, -20.5)
        val sm = screens()
        sm.push(HomeScreen(car))
        sm.push(NearbyMapScreen(car))
        val camRow = (sm.top.onGetTemplate() as PlaceListMapTemplate).itemList!!.items
            .map { it as Row }.first { it.title.toString().contains("Flock") }
        click(camRow)
        assertTrue(sm.top is PlaceFocusScreen)
        assertTrue(sm.stackSize <= 4)
    }

    @Test
    fun screensOnlyRefreshWhenTheirContentChanges() {
        val home = HomeScreen(car)
        home.onGetTemplate()
        assertFalse(home.needsRefresh())
        AlertLog.add(car, "waze:r2", null, Hit(Category.POLICE_REPORT, "Police reported", 85, "Waze report", "test"),
            null, following = false, lat = null, lon = null)
        assertTrue(home.needsRefresh())

        val alerts = RecentAlertsScreen(car)
        alerts.onGetTemplate()
        assertFalse(alerts.needsRefresh())
    }

    @Test
    fun everyScreenBuildsWhenEmptyNotScanningAndWithoutLocation() {
        ScanForegroundService.isRunning = false
        val all = listOf(
            HomeScreen(car), RecentAlertsScreen(car), CellsScreen(car),
            MoreScreen(car), NearbyMapScreen(car), LiveMapScreen(car)
        )
        all.forEach { it.onGetTemplate() }
    }

    @Test
    fun manyAlertsAndCamerasStayWithinLimits() {
        AlprStore.setForTest(List(500) { i -> KnownCamera("node/$i", 10.5 + i * 1e-5, -20.5, "Cam $i", null, null) })
        repeat(100) { i ->
            AlertLog.add(car, "alpr:node/$i", null, Hit(Category.ALPR, "Known plate camera ahead", 50 + i % 50, "x", "test"),
                null, following = false, lat = 10.5 + i * 1e-5, lon = -20.5)
        }
        fix(10.5, -20.5)
        val limit = CarUi.listLimit(car)
        assertTrue(rows(HomeScreen(car).onGetTemplate()).size <= limit)
        assertEquals(limit, rows(RecentAlertsScreen(car).onGetTemplate()).size)
        val map = NearbyMapScreen(car).onGetTemplate() as PlaceListMapTemplate
        assertTrue(map.itemList!!.items.size <= 6)
    }

    @Test
    fun alertButtonSnoozes() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        AlertActionReceiver().onReceive(ctx, android.content.Intent(AlertActionReceiver.ACTION_SNOOZE))
        assertTrue(Prefs.alertsSilenced(ctx))
        Prefs.setAlertsSnoozedUntil(ctx, 0L)
    }

    @Test
    fun alertNotificationIsLoggedAndHasCarButtons() {
        val ctx = ApplicationProvider.getApplicationContext<Application>()
        com.rfsentinel.app.util.NotificationHelper.createChannels(ctx)
        val hit = Hit(Category.ALPR, "Known plate camera ahead", 90, "Plate reader, ~200 m away", "test")
        com.rfsentinel.app.util.NotificationHelper.sendMapAlert(ctx, "alpr:node/5", hit, lat = 10.5, lon = -20.5)
        assertEquals("alpr:node/5", AlertLog.recent(ctx).first().key)
        val nm = ctx.getSystemService(android.app.NotificationManager::class.java)
        val posted = org.robolectric.Shadows.shadowOf(nm).allNotifications.last()
        val actions = androidx.car.app.notification.CarAppExtender(posted).actions
        assertEquals(listOf("Mute 30 min"), actions.map { it.title.toString() })
    }
}
