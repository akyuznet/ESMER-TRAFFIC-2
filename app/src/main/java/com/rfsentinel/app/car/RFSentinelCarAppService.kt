package com.rfsentinel.app.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator

/**
 * Android Auto entry point (Car App Library). The car shows template screens
 * driven by this service; scanning itself still runs in ScanForegroundService
 * on the phone.
 */
class RFSentinelCarAppService : CarAppService() {

    override fun createHostValidator(): HostValidator {
        val debuggable = applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0
        return if (debuggable) {
            // Lets the Desktop Head Unit and other test hosts connect to debug builds.
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .apply {
                    CarHosts.GEARSLIP_PACKAGES.forEach { addAllowedHost(it, CarHosts.GEARSLIP_CERT_SHA256) }
                }
                .build()
        }
    }

    override fun onCreateSession(): Session = object : Session() {
        override fun onCreateScreen(intent: Intent): Screen = openOnMap(carContext)
    }

    companion object {
        /** Android Auto opens on the map; the home list (Start / Stop, recent alerts, More) is under it, one Back away. */
        internal fun openOnMap(carContext: CarContext): Screen {
            carContext.getCarService(ScreenManager::class.java).push(HomeScreen(carContext))
            return HomeScreen.mapScreen(carContext)
        }
    }
}
