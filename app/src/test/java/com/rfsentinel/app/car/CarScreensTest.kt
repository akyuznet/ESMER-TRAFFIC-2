package com.rfsentinel.app.car

import android.app.Application
import androidx.car.app.OnDoneCallback
import androidx.car.app.model.ListTemplate
import androidx.car.app.model.Row
import androidx.car.app.testing.TestCarContext
import androidx.test.core.app.ApplicationProvider
import com.rfsentinel.app.service.ScanForegroundService
import com.rfsentinel.app.util.Prefs
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/**
 * Builds every Android Auto screen with the Car App testing library. Template
 * builders enforce the same limits Android Auto does (row counts, action counts,
 * allowed elements), so a template the car would reject fails here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CarScreensTest {

    private lateinit var car: TestCarContext

    @Before
    fun setUp() {
        car = TestCarContext.createCarContext(ApplicationProvider.getApplicationContext())
        SafeScreen.lastError = null
        com.rfsentinel.app.data.AlertLog.resetForTest()
        ScanForegroundService.isRunning = true
    }

    @After
    fun tearDown() {
        ScanForegroundService.isRunning = false
        ScanForegroundService.setLastFixForTest(null)
        com.rfsentinel.app.alpr.AlprStore.setForTest(emptyList())
        // A screen that failed to build shows an error message instead of crashing: catch that here.
        org.junit.Assert.assertNull("a car screen failed to render", SafeScreen.lastError)
    }

    @Test
    fun homeScreenShowsStatusNavigationAndButtons() {
        val t = HomeScreen(car).onGetTemplate() as ListTemplate
        val rows = t.singleList!!.items.map { it as Row }
        assertEquals(listOf("Recent alerts (0)", "More"), listOf(rows[1], rows.last()).map { it.title.toString() })
        assertTrue(rows[0].texts[0].toString().startsWith("Watching for cameras"))   // status headline
        assertTrue(rows[2].title.toString() in setOf("Live map & navigation", "Map: cameras around me"))
        val actions = t.actionStrip!!.actions
        assertEquals(2, actions.size)
        assertEquals("Stop", actions[0].title.toString())
        assertTrue(actions[1].title == null && actions[1].icon != null)             // icon-only mute
    }

    @Test
    fun androidAutoOpensOnTheMapWithHomeOneBackAway() {
        val first = RFSentinelCarAppService.openOnMap(car)
        assertTrue("the first screen is a map", first is LiveMapScreen || first is NearbyMapScreen)
        val under = car.getCarService(androidx.car.app.testing.TestScreenManager::class.java).screensPushed
        assertEquals("the home list is under it", listOf(HomeScreen::class.java), under.map { it.javaClass })
        first.onGetTemplate() // builds
    }

    @Test
    fun muteButtonTogglesAndRelabels() {
        val screen = HomeScreen(car)
        val mute = (screen.onGetTemplate() as ListTemplate).actionStrip!!.actions[1]
        mute.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        assertTrue(Prefs.alertsMuted(car))
        val t = screen.onGetTemplate() as ListTemplate
        assertTrue((t.singleList!!.items[0] as Row).texts[0].toString().contains("muted"))
        val relabeled = t.actionStrip!!.actions[1]
        relabeled.onClickDelegate!!.sendClick(object : OnDoneCallback {})
        assertTrue(!Prefs.alertsMuted(car))
    }

    @Test
    fun liveMapBuildsWithPanZoomAndNavigationPanel() {
        val screen = LiveMapScreen(car)
        val t = screen.onGetTemplate() as androidx.car.app.navigation.model.MapWithContentTemplate
        val strip = t.mapController!!.mapActionStrip!!
        assertTrue(strip.actions.any { it.type == androidx.car.app.model.Action.TYPE_PAN })
        assertEquals(4, strip.actions.size)
        val rows = (t.contentTemplate as ListTemplate).singleList!!.items.map { (it as Row).title.toString() }
        assertTrue(rows.contains("Navigate to..."))
    }

    @Test
    fun cameraFocusScreenCentresOnOnePlaceWithNavigate() {
        fun build() = PlaceFocusScreen(car, "Speed camera (50 km/h)", "Mapped in OpenStreetMap", 10.51, -20.5,
            androidx.car.app.model.CarColor.YELLOW, "S").onGetTemplate() as androidx.car.app.model.PlaceListMapTemplate
        // Without a position yet (no distance) and with one (DistanceSpan): both must build.
        ScanForegroundService.setLastFixForTest(null)
        assertEquals(1, build().itemList!!.items.size)
        ScanForegroundService.setLastFixForTest(android.location.Location("test").apply { latitude = 10.5; longitude = -20.5 })
        val t = build()
        assertEquals(1, t.itemList!!.items.size)
        assertEquals("Navigate", t.actionStrip!!.actions.single().title.toString())
        ScanForegroundService.setLastFixForTest(null)
    }

    @Test
    fun nearbyMapListsTheClosestCameras() {
        // Synthetic positions: you at 10.5, -20.5.
        com.rfsentinel.app.alpr.AlprStore.setForTest(listOf(
            com.rfsentinel.app.alpr.KnownCamera("node/1", 10.503, -20.5, "Flock Safety", "Example PD", 90),
            com.rfsentinel.app.alpr.KnownCamera("node/2", 10.51, -20.5, "Motorola", null, null),
            com.rfsentinel.app.alpr.KnownCamera("node/3", 11.5, -20.5, "Far away", null, null)
        ))
        val items = NearbyMapScreen.nearby(10.5, -20.5, 6)
        assertEquals(2, items.size)                           // the far camera (~110 km) is outside the search radius
        assertEquals("Flock Safety (ALPR)", items[0].title)
        assertEquals("330 m", NearbyMapScreen.distanceText(items[0].distanceM))
        assertEquals("1.1 km", NearbyMapScreen.distanceText(items[1].distanceM))

        // The template (host-drawn map + places) builds within Android Auto's limits - with a
        // location, so the rows are really there (each needs a DistanceSpan or build() throws).
        com.rfsentinel.app.service.ScanForegroundService.setLastFixForTest(
            android.location.Location("test").apply { latitude = 10.5; longitude = -20.5 }
        )
        val t = NearbyMapScreen(car).onGetTemplate() as androidx.car.app.model.PlaceListMapTemplate
        assertEquals(2, t.itemList!!.items.size)
        assertTrue(t.itemList!!.items.size <= CarUi.listLimit(car))
        com.rfsentinel.app.service.ScanForegroundService.setLastFixForTest(null)
        com.rfsentinel.app.alpr.AlprStore.setForTest(emptyList())
    }

    @Test
    fun notScanningHomeOffersStart() {
        ScanForegroundService.isRunning = false
        val t = HomeScreen(car).onGetTemplate() as ListTemplate
        assertEquals("Start", t.actionStrip!!.actions[0].title.toString())
        assertEquals("Not scanning", (t.singleList!!.items[0] as Row).title.toString())
    }
}
