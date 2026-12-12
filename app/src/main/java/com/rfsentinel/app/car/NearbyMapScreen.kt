package com.rfsentinel.app.car

import android.location.Location
import androidx.car.app.CarContext
import androidx.car.app.model.CarColor
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import com.rfsentinel.app.alpr.AlprStore
import com.rfsentinel.app.alpr.KnownCameras
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * Android Auto: the closest known plate, speed and red-light cameras (OpenStreetMap, downloaded on
 * the phone) on the car's own map with distances. The car host draws the map; we only supply places.
 */
class NearbyMapScreen(carContext: CarContext) : LiveScreen(carContext, periodMs = 5_000L, preciseLocation = true) {

    /** One row: a known camera. */
    data class Item(val title: String, val detail: String, val lat: Double, val lon: Double, val distanceM: Double,
                    val kind: com.rfsentinel.app.alpr.KnownCamera.Kind? = null,
                    /** The known camera this row shows (opens its own view with the ignore toggle). */
                    val camera: com.rfsentinel.app.alpr.KnownCamera? = null)

    override fun contentKey(): Any {
        val me = CarUi.currentLocation(carContext) ?: return "no fix"
        val items = nearby(me.latitude, me.longitude, CarUi.listLimit(carContext).coerceAtMost(6))
        return listOf(AlprStore.cameras.size) + items.map {
            "${it.title}|${(it.distanceM / 10).toInt()}|${it.camera?.let { c -> com.rfsentinel.app.alpr.IgnoredCameras.contains(carContext, c.osmId) }}"
        }
    }

    override fun render(): Template {
        val me = CarUi.currentLocation(carContext)
        if (me != null) autoDownloadAround(me)
        val limit = CarUi.listLimit(carContext).coerceAtMost(6)
        val items = if (me == null) emptyList() else nearby(me.latitude, me.longitude, limit)

        val noItems = when {
            me == null -> "Waiting for your location..."
            items.isNotEmpty() -> null
            AlprStore.cameras.isEmpty() -> "No known cameras downloaded - on your phone: Map > menu > Download nearby cameras"
            else -> "No known cameras within ${com.rfsentinel.app.util.Units.km((SEARCH_RADIUS_M / 1000).toInt())}"
        }
        return mapTemplate("Cameras nearby", items.map { row(it) }, location = me, noItems = noItems)
    }

    private fun row(it: Item): Row {
        val ignored = it.camera != null && com.rfsentinel.app.alpr.IgnoredCameras.contains(carContext, it.camera.osmId)
        val color = when {
            ignored -> CarColor.createCustom(0xFF9E9E9E.toInt(), 0xFF9E9E9E.toInt())
            it.kind != null -> cameraColor(it.kind).let { c -> CarColor.createCustom(c, c) }
            else -> CarColor.YELLOW
        }
        val label = it.kind?.let { k -> cameraLabel(k) } ?: "!"
        return mapRow(it.title, it.detail + if (ignored) " · alerts off" else "", it.lat, it.lon, it.distanceM, color, label) {
            if (it.camera != null) screenManager.push(PlaceFocusScreen.forCamera(carContext, it.camera))
            else screenManager.push(PlaceFocusScreen(carContext, it.title, it.detail, it.lat, it.lon, color, label))
        }
    }

    /** Fetches the cameras within ~20 km when that area isn't cached yet, then refreshes. */
    private fun autoDownloadAround(me: Location) {
        if (!com.rfsentinel.app.util.Prefs.autoCameras(carContext)) return
        val dLat = 0.18
        val dLon = 0.18 / kotlin.math.max(0.1, kotlin.math.cos(Math.toRadians(me.latitude)))
        val (s, w, n, e) = listOf(me.latitude - dLat, me.longitude - dLon, me.latitude + dLat, me.longitude + dLon)
        if (!AlprStore.needsDownload(s, w, n, e)) return
        lifecycleScope.launch {
            if (AlprStore.autoDownload(carContext, s, w, n, e)) invalidate()
        }
    }

    companion object {
        /** The list shows only the nearest few, so look well ahead along the road. */
        const val SEARCH_RADIUS_M = 20_000.0

        /** Nearest known cameras, closest first (pure; unit-tested). */
        fun nearby(lat: Double, lon: Double, limit: Int): List<Item> =
            KnownCameras.near(AlprStore.cameras, lat, lon, SEARCH_RADIUS_M).map { (c, d) ->
                Item(c.label, c.operator ?: (c.direction?.let { "faces $it°" } ?: "mapped in OpenStreetMap"),
                    c.lat, c.lon, d, kind = c.type, camera = c)
            }.take(limit)

        /** Marker colour of a camera kind: the same as the phone map's camera icons. */
        fun cameraColor(kind: com.rfsentinel.app.alpr.KnownCamera.Kind): Int = com.rfsentinel.app.ui.MapIcons.cameraColor(kind)

        /** Marker letter: P(late reader), S(peed), R(ed light). */
        fun cameraLabel(kind: com.rfsentinel.app.alpr.KnownCamera.Kind) = when (kind) {
            com.rfsentinel.app.alpr.KnownCamera.Kind.SPEED -> "S"
            com.rfsentinel.app.alpr.KnownCamera.Kind.RED_LIGHT -> "R"
            com.rfsentinel.app.alpr.KnownCamera.Kind.ALPR -> "P"
        }

        /** Metres below 1 km (rounded to 10 m), else kilometres with one decimal. */
        fun distanceOf(m: Double): androidx.car.app.model.Distance =
            if (com.rfsentinel.app.util.Units.imperial) {
                val ft = m * 3.28084
                if (ft < 1000) androidx.car.app.model.Distance.create(((ft / 10).roundToInt() * 10).toDouble(), androidx.car.app.model.Distance.UNIT_FEET)
                else androidx.car.app.model.Distance.create(m / 1609.344, androidx.car.app.model.Distance.UNIT_MILES_P1)
            }
            else if (m < 1000) androidx.car.app.model.Distance.create(((m / 10).roundToInt() * 10).toDouble(), androidx.car.app.model.Distance.UNIT_METERS)
            else androidx.car.app.model.Distance.create(m / 1000, androidx.car.app.model.Distance.UNIT_KILOMETERS_P1)

        /** To 10 m (a car list is read at a glance and redrawn as you move), or feet / miles in imperial. */
        fun distanceText(m: Double) = if (com.rfsentinel.app.util.Units.imperial) com.rfsentinel.app.util.Units.distance(m)
            else if (m < 1000) "${(m / 10).roundToInt() * 10} m" else String.format(java.util.Locale.US, "%.1f km", m / 1000)
    }
}
