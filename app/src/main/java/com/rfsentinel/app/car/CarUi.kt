package com.rfsentinel.app.car

import androidx.annotation.DrawableRes
import androidx.car.app.CarContext
import androidx.car.app.constraints.ConstraintManager
import androidx.car.app.model.CarColor
import androidx.car.app.model.CarIcon
import androidx.core.graphics.drawable.IconCompat

/** Shared helpers for the Android Auto screens. */
object CarUi {

    const val WEAK_COLOR = 0xFFB26A00.toInt()
    const val CLEAR_COLOR = 0xFF2E7D32.toInt()
    const val DANGER_COLOR = 0xFFB3261E.toInt()
    const val PROBABLE_COLOR = 0xFFC8431A.toInt()

    fun icon(context: CarContext, @DrawableRes res: Int, color: Int? = null): CarIcon {
        val b = CarIcon.Builder(IconCompat.createWithResource(context, res))
        if (color != null) b.setTint(CarColor.createCustom(color, color))
        return b.build()
    }

    /** Where the driver is: the scanner's latest fix, else the phone's last known position. */
    @android.annotation.SuppressLint("MissingPermission") // checked via Permissions
    fun currentLocation(context: android.content.Context): android.location.Location? {
        // Debug demo only: a made-up position, so screenshots never show the real one.
        com.rfsentinel.app.ui.DemoData.fakeLocation?.let { return it }
        // Navigation keeps its own 1 s GPS fixes; use whichever fix is newer.
        val nav = com.rfsentinel.app.nav.Navigator.lastFix
        val scan = com.rfsentinel.app.service.ScanForegroundService.lastFix
        listOfNotNull(nav, scan).maxByOrNull { it.elapsedRealtimeNanos }?.let { return it }
        if (!com.rfsentinel.app.util.Permissions.granted(context, android.Manifest.permission.ACCESS_FINE_LOCATION)) return null
        val lm = context.getSystemService(android.location.LocationManager::class.java) ?: return null
        return listOf(android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER)
            .mapNotNull { p -> runCatching { lm.getLastKnownLocation(p) }.getOrNull() }
            .maxByOrNull { it.time }
    }

    /** Hands a spot to the car's navigation app (Google Maps, Waze...). */
    fun navigateTo(context: CarContext, lat: Double, lon: Double) {
        try {
            context.startCarApp(
                android.content.Intent(CarContext.ACTION_NAVIGATE,
                    android.net.Uri.parse(String.format(java.util.Locale.US, "geo:%.7f,%.7f", lat, lon)))
            )
        } catch (e: Exception) {
            androidx.car.app.CarToast.makeText(context, "No navigation app available", androidx.car.app.CarToast.LENGTH_SHORT).show()
        }
    }

    /** Max rows the car allows in a list (typically 6 while driving). */
    fun listLimit(context: CarContext): Int = runCatching {
        context.getCarService(ConstraintManager::class.java)
            .getContentLimit(ConstraintManager.CONTENT_LIMIT_TYPE_LIST)
    }.getOrDefault(6).coerceAtLeast(1)

    /** Coarse on purpose: a screen only refreshes when what it shows changes. */
    fun ageText(ms: Long): String = when {
        ms < 5_000 -> "now"
        ms < 60_000 -> "under a minute ago"
        ms < 3_600_000 -> "${ms / 60_000} min ago"
        else -> "${ms / 3_600_000} h ago"
    }

    /**
     * The next known camera on your way (see KnownCameras.ahead): needs a GPS heading
     * while moving; parked, the nearest within 1 km. Silenced cameras are left out.
     */
    fun nextCamera(context: android.content.Context): Pair<com.rfsentinel.app.alpr.KnownCamera, Double>? {
        val cams = com.rfsentinel.app.alpr.AlprStore.cameras
        if (cams.isEmpty()) return null
        val me = currentLocation(context) ?: return null
        val moving = me.hasBearing() && me.hasSpeed() && me.speed > 2f
        return com.rfsentinel.app.alpr.KnownCameras.ahead(
            cams, me.latitude, me.longitude, if (moving) me.bearing else null,
            directionOf = { com.rfsentinel.app.alpr.CameraDirections.of(context, it) }
        ) { com.rfsentinel.app.alpr.IgnoredCameras.contains(context, it.osmId) }
    }

    /** Alert sound state for the home screen and the More screen ("" when sound is on). */
    fun silencedText(context: android.content.Context, now: Long = System.currentTimeMillis()): String {
        val until = com.rfsentinel.app.util.Prefs.alertsSnoozedUntil(context)
        return when {
            com.rfsentinel.app.util.Prefs.alertsMuted(context) -> "Alert sound muted"
            now < until -> "Alerts snoozed until " +
                java.text.DateFormat.getTimeInstance(java.text.DateFormat.SHORT).format(java.util.Date(until))
            else -> ""
        }
    }

    /** Headline for the home screen, mirroring the phone's banner: a camera close by, a police aircraft or a Waze report. */
    fun threat(threshold: Int, ambient: com.rfsentinel.app.online.AmbientThreats.Threat? = null): Pair<Int, String> = when {
        ambient == null -> CLEAR_COLOR to "All clear"
        ambient.score >= 85 -> DANGER_COLOR to ambient.label
        ambient.score >= threshold -> PROBABLE_COLOR to ambient.label
        else -> WEAK_COLOR to ambient.label
    }
}
