package com.rfsentinel.app.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import androidx.core.location.LocationListenerCompat
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.service.quicksettings.TileService
import android.util.Log
import androidx.annotation.VisibleForTesting
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.rfsentinel.app.RFSentinelApp
import com.rfsentinel.app.alpr.AlprStore
import com.rfsentinel.app.alpr.KnownCameras
import com.rfsentinel.app.data.AlertKind
import com.rfsentinel.app.detect.Category
import com.rfsentinel.app.detect.Hit
import com.rfsentinel.app.ui.StatusWidget
import com.rfsentinel.app.util.AlertPlayer
import com.rfsentinel.app.util.NotificationHelper
import com.rfsentinel.app.util.Prefs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * The service that runs while the app is on: camera, school zone, speed and Waze warnings from the GPS and the
 * online feeds and, when present, the RTL-SDR radio.
 */
class ScanForegroundService : Service() {

    companion object {
        /** A watched talkgroup's call: the user asked for it, like a watched frequency. */
        const val P25_CONFIDENCE = 70
        private const val PAGER_ALERT_GAP_MS = 60_000L
        /** A talkgroup's radio heard on the site's input, [snr] dB above the noise ([min]: the radio threshold): near you. */
        fun p25InputConfidence(snr: Int, min: Int) = if (snr >= min + 10) 75 else 60
        /** A P25 radio heard checking in with the site, nobody talking: one report per radio this often. */
        private const val P25_NEARBY_GAP_MS = 2 * 60_000L
        /** Tire sensors that follow you within this of the first one are your own car's, learned instead of alerted. */
        private const val TPMS_LEARN_MS = 60 * 60_000L
        /** One tire-sensor follow alert this often: a car has four sensors. */
        private const val TPMS_ALERT_GAP_MS = 10 * 60_000L
        private const val TPMS_CONFIDENCE = 60
        /** A talkgroup much busier than usual: probable, not certain (an event, a shift change, a drill). */
        private const val P25_UNUSUAL_CONFIDENCE = 55
        private const val P25_UNUSUAL_CHECK_MS = 5 * 60_000L
        /** One unusual-activity alert per talkgroup this often. */
        private const val P25_UNUSUAL_AGAIN_MS = 2 * 60 * 60_000L
        /** "GPS connected" again only after the fix was lost this long. */
        private const val GPS_RECONNECT_MS = 120_000L
        /** The latest position's time and accuracy, for the GPS dot (null: none while scanning). */
        @Volatile var gpsAt = 0L; private set
        @Volatile var gpsAccuracyM: Float? = null; private set
        /** How old the latest position may get before the GPS dot calls it lost: fixes come every ~20 s on balanced. */
        @Volatile var gpsStaleMs = 10_000L; private set
        /** No fused fix this long after asking (precise / balanced): raw GPS and network fill in. */
        private const val FUSED_SILENT_FAST_MS = 15_000L
        private const val FUSED_SILENT_MS = 30_000L

        private const val TAG = "ScanForegroundService"
        const val ACTION_STOP = "com.rfsentinel.app.action.STOP"
        /** Re-evaluates location updates, e.g. after the cameras or the settings that need GPS changed. */
        const val ACTION_REFRESH_LOCATION = "com.rfsentinel.app.action.REFRESH_LOCATION"

        private const val STATUS_INTERVAL_MS = 10_000L
        /** Each periodic job holds a short wake lock only while it runs. */
        private const val WAKE_SLICE_MS = 10_000L
        private const val KNOWN_ALPR_REPEAT_MS = 30 * 60_000L
        /** The passed alerts log drops its old records this often while scanning runs (and after each new one). */
        private const val PASS_LOG_PRUNE_MS = 60 * 60_000L
        /** A camera waits this long for the map's roads along your way before the plain heading test decides. */
        private const val CAMERA_ROAD_HOLD_MS = 5_000L
        private const val CELL_CHECK_MS = 15_000L
        private const val CELL_REPEAT_MS = 30 * 60_000L
        /** A network fix this soon after a raw GPS fix is ignored. */
        private const val RAW_GPS_PREFERRED_MS = 10_000L

        /**
         * Maps on screen (phone or car). While any is, location switches to precise
         * GPS so your position on them is exact.
         */
        private val mapViewers = java.util.concurrent.atomic.AtomicInteger(0)
        val mapVisible: Boolean get() = mapViewers.get() > 0

        fun mapShown(context: Context) { mapViewers.incrementAndGet(); refreshLocation(context) }
        fun mapHidden(context: Context) { mapViewers.updateAndGet { (it - 1).coerceAtLeast(0) }; refreshLocation(context) }

        /** Re-applies the location mode of a running scan (never starts one). */
        private fun refreshLocation(context: Context) {
            // The debug demo pretends to scan: never start real location updates for it.
            if (!isRunning || com.rfsentinel.app.ui.DemoData.fakeLocation != null) return
            runCatching {
                context.startService(Intent(context, ScanForegroundService::class.java).setAction(ACTION_REFRESH_LOCATION))
            }
        }

        /** Latest location fix while scanning (for the car map), or null. */
        @Volatile
        var lastFix: Location? = null
            private set

        /** Tests only: pretend the scanner has this fix. */
        @androidx.annotation.VisibleForTesting
        fun setLastFixForTest(l: Location?) { lastFix = l }

        /** True while an instance is alive in this process. Source of truth for the UI. */
        @Volatile
        var isRunning = false
            @VisibleForTesting internal set

        fun start(context: Context) {
            ContextCompat.startForegroundService(context, Intent(context, ScanForegroundService::class.java))
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, ScanForegroundService::class.java))
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wakeLock: PowerManager.WakeLock? = null

    /**
     * Results arrive on the main thread (the RTL-SDR's, the online feeds', the GPS checks').
     * They are handled here instead, one at a time in arrival order, so the UI never stalls.
     */
    private lateinit var pipelineThread: HandlerThread
    private lateinit var pipeline: Handler

    private var housekeepingJob: Job? = null
    private var cellJob: Job? = null
    private var bubbleJob: Job? = null
    private var radarJob: Job? = null
    private var cellMonitor: CellMonitor? = null
    private val lastCellAlert = HashMap<String, Long>()

    @Volatile private var lastLocation: Location? = null
    private var locationListening = false
    /** 0 = balanced, 1 = precise every 3 s, 2 = precise every second (near a spot the close warning watches). */
    private var locationMode = 0
    private val locatingHandler = android.os.Handler(Looper.getMainLooper())
    /** Radar-detector sound style: last good GPS fix, to say "GPS connected" when it locks or comes back. */
    private var lastGoodGpsAt = 0L

    /**
     * Fused location can stay silent on a phone without Google's location services: if it hasn't
     * given a single fix by [backstopCheck], raw GPS / network fill in until it does.
     */
    private var fusedEverFixed = false
    private var backstopOn = false
    private val backstopListener = LocationListenerCompat { onFix(it) }
    private val backstopCheck = Runnable { engageBackstop() }

    private val locationListener = LocationListenerCompat {
        if (it.provider == LocationManager.FUSED_PROVIDER && !fusedEverFixed) {
            fusedEverFixed = true
            locatingHandler.removeCallbacks(backstopCheck)
            if (backstopOn) {
                Log.i(TAG, "Fused location is giving fixes: raw GPS backstop off")
                runCatching { (getSystemService(LOCATION_SERVICE) as LocationManager).removeUpdates(backstopListener) }
                backstopOn = false
            }
        }
        onFix(it)
    }

    /** When raw GPS last gave a fix (backstop, or a phone without fused location). */
    private var lastRawGpsAt = 0L

    private fun onFix(it: Location) {
        // Raw GPS and network run side by side: while GPS gives fixes, the coarser network ones would make the
        // position jump back and forth between the two.
        if (it.provider == LocationManager.GPS_PROVIDER) lastRawGpsAt = System.currentTimeMillis()
        else if (it.provider == LocationManager.NETWORK_PROVIDER && System.currentTimeMillis() - lastRawGpsAt < RAW_GPS_PREFERRED_MS) return
        if (it.provider == LocationManager.GPS_PROVIDER && it.hasAccuracy() && it.accuracy <= 50f) {
            val now = System.currentTimeMillis()
            if (now - lastGoodGpsAt > GPS_RECONNECT_MS) AlertPlayer.gpsConnected(this)
            lastGoodGpsAt = now
        }
        lastLocation = it
        lastFix = it
        if (it.hasAccuracy()) { gpsAt = System.currentTimeMillis(); gpsAccuracyM = it.accuracy }
        com.rfsentinel.app.ui.MapGps.offer(it)
        if (!it.hasAccuracy() || it.accuracy <= 50f) com.rfsentinel.app.alpr.UpcomingAlerts.onFix(it.latitude, it.longitude)
        com.rfsentinel.app.ui.CenterAlert.onFix(it)
        checkKnownAlpr(it)
        checkSchoolZone(it)
        // The kinds of spot the close warning is on for (Settings > Slow down siren for); none while it's off.
        val closeSources = if (Prefs.closeWarning(this)) Prefs.closeWarningSources(this) else emptySet()
        val closeNow = com.rfsentinel.app.alpr.UpcomingAlerts.anyClose(closeSources)
        if (closeNow != closeAhead) { closeAhead = closeNow; updateLocationUpdates() } // a fix every second near one
        checkCloseWarning(it, closeSources)
        checkOverSpeed(it)
        checkPassed(it)
        cellMonitor?.onLocation(it)
    }

    /** Known plate cameras: distance at the previous fix, and when each last alerted. */
    private val alprLastDistance = HashMap<String, Double>()
    private val alprLastAlert = HashMap<String, Long>()
    /** Cameras that warned quietly because they were off your road; said once you're on it. */
    private val alprQuiet = HashSet<String>()
    /** When each camera started waiting for the map's roads (see [CAMERA_ROAD_HOLD_MS]). */
    private val alprHeld = HashMap<String, Long>()
    /** Your road ahead from the map's roads, for the camera warnings ([Prefs.voiceOnlyOnRoad]). */
    private val camRoad = com.rfsentinel.app.online.AheadOnRoad()

    /**
     * Whether [cam], [d] metres away, is on the road you're on, ahead: true / false from the map's roads, null
     * while they can't tell (not loaded yet, no heading). A red-light camera whose direction isn't known counts
     * when it is within the tolerance of your road at all - at your own intersection it may watch your lane.
     */
    private fun cameraOnMyWay(loc: Location, cam: com.rfsentinel.app.alpr.KnownCamera, d: Double, path: com.rfsentinel.app.online.RoadMatch.Path?): Boolean? {
        val tol = Prefs.onRoadToleranceM(this).toDouble()
        if (d <= tol) return true // right here
        if (path == null) return null
        if (cam.type == com.rfsentinel.app.alpr.KnownCamera.Kind.RED_LIGHT &&
            com.rfsentinel.app.alpr.CameraDirections.of(this, cam) == null) {
            val (off, ahead) = com.rfsentinel.app.online.RoadMatch.offset(path, cam.lat, cam.lon) ?: return null
            if (ahead && off <= tol) return true
        }
        return when (com.rfsentinel.app.online.RoadMatch.check(path, cam.lat, cam.lon, tol).first) {
            com.rfsentinel.app.online.RoadMatch.Verdict.ON_MY_ROAD -> true
            com.rfsentinel.app.online.RoadMatch.Verdict.OTHER_ROAD, com.rfsentinel.app.online.RoadMatch.Verdict.BEHIND -> false
            else -> null
        }
    }

    /** Without the map's roads: inside a strip along your heading (the tolerance wide, widening with distance). Null without a heading. */
    private fun cameraInCorridor(loc: Location, cam: com.rfsentinel.app.alpr.KnownCamera, d: Double): Boolean? {
        val h = camRoad.headingOf(loc) ?: return null
        val w = com.rfsentinel.app.online.WazePolice.where(loc.latitude, loc.longitude, h, cam.lat, cam.lon)
        return w.maybeOnMyWay(Prefs.onRoadToleranceM(this).toDouble())
    }

    override fun onCreate() {
        super.onCreate()
        NotificationHelper.createChannels(this)
        // School zones: loaded, and new term dates fetched from Transport for NSW when a month old.
        com.rfsentinel.app.limits.SchoolZones.start(this)
        com.rfsentinel.app.alpr.CameraUpdate.start(this) // the built-in camera list's monthly refresh

        pipelineThread = HandlerThread("rf-pipeline").apply { start() }
        pipeline = Handler(pipelineThread.looper)

        val pm = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "RFSentinel::ScanWakeLock")
        wakeLock?.setReferenceCounted(false)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_REFRESH_LOCATION) {
            // A settings refresh must never start a scan by itself.
            if (!isRunning) { stopSelf(); return START_NOT_STICKY }
            updateLocationUpdates()
            return START_STICKY
        }
        if (!enterForeground()) {
            stopSelf()
            return START_NOT_STICKY
        }

        if (!isRunning) {
            lastGoodGpsAt = 0L
            gpsAt = 0L; gpsAccuracyM = null
            AlertPlayer.preload(this)
            AlertPlayer.startup(this)
            serviceScope.launch { pruneOldData() }
        }

        // What the SDR does (Settings > RTL-SDR radio): any mix, in turns.
        val radioOn = Prefs.categoryEnabled(this, Category.RADIO)
        val sdrModes = listOfNotNull(
            com.rfsentinel.app.sdr.SdrRadio.Mode.SWEEP.takeIf { radioOn && Prefs.sdrSweep(this) },
            com.rfsentinel.app.sdr.SdrRadio.Mode.ADSB.takeIf { Prefs.sdrAdsb(this) && Prefs.categoryEnabled(this, Category.AIRCRAFT) },
            com.rfsentinel.app.sdr.SdrRadio.Mode.P25.takeIf { radioOn && Prefs.sdrP25(this) },
            com.rfsentinel.app.sdr.SdrRadio.Mode.PAGER.takeIf { radioOn && Prefs.sdrPager(this) },
            com.rfsentinel.app.sdr.SdrRadio.Mode.TPMS.takeIf { radioOn && Prefs.sdrTpms(this) }
        ).toSet()
        com.rfsentinel.app.sdr.SdrRadio.modes = sdrModes
        com.rfsentinel.app.sdr.SdrRadio.turnMs = com.rfsentinel.app.sdr.SdrRadio.Mode.entries.associateWith { Prefs.sdrTurnS(this, it) * 1000L }
        com.rfsentinel.app.sdr.SdrRadio.stayOnActivity = Prefs.sdrStay(this)
        com.rfsentinel.app.sdr.SdrRadio.onP25Call = { tg -> pipeline.post { onP25Call(tg) } }
        com.rfsentinel.app.sdr.SdrRadio.p25Inputs = Prefs.p25Inputs(this)
        com.rfsentinel.app.sdr.SdrRadio.p25Record = Prefs.p25Record(this)
        com.rfsentinel.app.sdr.SdrRadio.saveCalls = Prefs.p25SaveCalls(this)
        com.rfsentinel.app.sdr.P25Transcribe.enabled = Prefs.p25Transcribe(this)
        com.rfsentinel.app.sdr.SdrRadio.p25Listen = com.rfsentinel.app.sdr.SdrRadio.Listen.entries[Prefs.p25Listen(this)]
        com.rfsentinel.app.sdr.SdrRadio.voiceSettingsChanged()
        com.rfsentinel.app.sdr.SdrRadio.sweepListen = Prefs.radioListen(this)
        com.rfsentinel.app.sdr.SdrRadio.sweepRecord = Prefs.radioRecord(this)
        com.rfsentinel.app.sdr.SdrRadio.p25Watched = com.rfsentinel.app.sdr.P25Log.watched(Prefs.p25Talkgroups(this))
        com.rfsentinel.app.sdr.SdrRadio.p25Mute = Prefs.p25Mute(this)
        com.rfsentinel.app.sdr.SdrRadio.p25Priority = Prefs.p25Priority(this)
        com.rfsentinel.app.sdr.SdrRadio.p25Lockout = Prefs.p25Lockout(this)
        com.rfsentinel.app.sdr.SdrRadio.pagerChannel = Prefs.pagerChannel(this)
        com.rfsentinel.app.sdr.SdrRadio.onPagerPage = { page -> pipeline.post { onPagerPage(page) } }
        com.rfsentinel.app.sdr.SdrRadio.onP25Input = { call, hz, snr -> pipeline.post { onP25Input(call, hz, snr) } }
        com.rfsentinel.app.sdr.SdrRadio.onP25Nearby = { msg, snr, tg -> pipeline.post { onP25Nearby(msg, snr, tg) } }
        com.rfsentinel.app.sdr.SdrRadio.onTpms = { r -> pipeline.post { onTpms(r) } }
        com.rfsentinel.app.sdr.SdrRadio.location = { (lastLocation ?: lastFix)?.let { it.latitude to it.longitude } }
        com.rfsentinel.app.sdr.SdrRadio.onAircraft = { planes, unlocated ->
            if (onlineWatch.localAircraft(planes, unlocated)) com.rfsentinel.app.sdr.SdrRadio.activity(com.rfsentinel.app.sdr.SdrRadio.Mode.ADSB)
        }
        if (Prefs.SDR && (sdrModes.isNotEmpty() || radioOn)) {
            // Settings > RTL-SDR radio: bands, excluded ranges, watched frequencies, sensitivity (re-read on every refresh).
            com.rfsentinel.app.sdr.SdrRadio.config = com.rfsentinel.app.sdr.RadioSettings.config(this)
            com.rfsentinel.app.sdr.FreqNames.load(this)
            com.rfsentinel.app.sdr.SdrRadio.start(this) { e -> pipeline.post { onRadio(e) } }
        }
        else com.rfsentinel.app.sdr.SdrRadio.stop(this)
        updateLocationUpdates()
        startHousekeeping()
        startCellChecks()
        startGnssChecks()
        onlineWatch.sync()
        startBubble()
        startRadarBeep()

        isRunning = true
        refreshTile()
        StatusWidget.updateAll(this)
        return START_STICKY
    }

    /**
     * Promotes the service to the foreground. The `location` type is what lets
     * the GPS (camera and speed warnings) keep working in
     * the background, but Android only allows it when location permission is
     * granted AND the start came from a foreground context. When started from
     * boot it can be refused, so fall back to `connectedDevice` alone.
     */
    private fun enterForeground(): Boolean {
        val notification = NotificationHelper.buildServiceNotification(this, "Watching for cameras and speed limits...")
        val hasLocation = hasFineLocation()
        val types = mutableListOf<Int>()
        if (hasLocation) {
            types += ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE or
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        }
        types += ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE

        for (type in types) {
            try {
                ServiceCompat.startForeground(this, NotificationHelper.SERVICE_NOTIFICATION_ID, notification, type)
                return true
            } catch (e: Exception) {
                // SecurityException / ForegroundServiceStartNotAllowedException / InvalidForegroundServiceTypeException
                Log.w(TAG, "startForeground refused for type $type", e)
            }
        }
        return false
    }

    private fun hasFineLocation() = ContextCompat.checkSelfPermission(
        this, Manifest.permission.ACCESS_FINE_LOCATION
    ) == PackageManager.PERMISSION_GRANTED

    /**
     * Location is needed for follower alerts, known-camera and speed warnings, the map and the online sources.
     * While watching for cameras, GPS fixes come every ~3 s / 5 m; otherwise balanced fixes every ~20 s / 25 m
     * to save battery. Near a spot the close warning watches, every second.
     */
    @SuppressLint("MissingPermission") // checked by hasFineLocation()
    fun updateLocationUpdates() {
        // A fix a second near a camera the close warning watches.
        val locating = closeAhead
        val wanted = hasFineLocation() &&
            (Prefs.followerAlerts(this) || knownAlprActive() || Prefs.overSpeedAlerts(this) ||
                mapVisible || onlineActive() || locating)
        // Frequent fixes while watching for known cameras (at highway speed a 20 s interval could skip right past one).
        val fast = knownAlprActive() || Prefs.overSpeedAlerts(this) || mapVisible || locating
        val mode = when { locating -> 2; fast -> 1; else -> 0 }
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        if (locationListening && (!wanted || mode != locationMode)) {
            stopLocationUpdates(lm)
        }
        if (wanted && !locationListening) {
            locationMode = mode
            val fused = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && lm.hasProvider(LocationManager.FUSED_PROVIDER)
            if (fused) {
                requestFixes(lm, listOf(LocationManager.FUSED_PROVIDER), locationListener)
                when {
                    backstopOn -> requestFixes(lm, rawProviders(lm), backstopListener)
                    // The first fused fix can take a while on a balanced, 20 s request.
                    !fusedEverFixed -> locatingHandler.postDelayed(backstopCheck, if (fast) FUSED_SILENT_FAST_MS else FUSED_SILENT_MS)
                }
            } else requestFixes(lm, rawProviders(lm), locationListener)
            requestDotFixes(lm)
            locationListening = true
        }
    }

    private fun rawProviders(lm: LocationManager) =
        listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER).filter { lm.isProviderEnabled(it) }

    @SuppressLint("MissingPermission") // only called from updateLocationUpdates(), which checks it
    private fun requestFixes(lm: LocationManager, providers: List<String>, listener: LocationListenerCompat) {
        val locating = locationMode == 2
        val fast = locationMode >= 1
        val intervalMs = if (locating) 1_000L else 3_000L
        providers.forEach { p ->
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    // Fused location defaults to "balanced" (often WiFi/cell, ~100 m, and
                    // paused while it thinks you're stationary): too coarse to warn about a
                    // camera a few hundred metres ahead. Fast mode asks for real GPS.
                    val request = android.location.LocationRequest.Builder(if (fast) intervalMs else 20_000L)
                        .setQuality(
                            if (fast) android.location.LocationRequest.QUALITY_HIGH_ACCURACY
                            else android.location.LocationRequest.QUALITY_BALANCED_POWER_ACCURACY
                        )
                        .setMinUpdateDistanceMeters(if (locating) 0f else if (fast) 5f else 25f)
                        .build()
                    lm.requestLocationUpdates(p, request, mainExecutor, listener)
                } else if (fast) lm.requestLocationUpdates(p, intervalMs, if (locating) 0f else 5f, listener, Looper.getMainLooper())
                else lm.requestLocationUpdates(p, 20_000L, 25f, listener, Looper.getMainLooper())
                lm.getLastKnownLocation(p)?.let { if (lastLocation == null) lastLocation = it }
            } catch (e: Exception) {
                Log.w(TAG, "Location provider $p unavailable", e)
            }
        }
    }

    /** No fused fix yet: GPS and network join in (fused stays on, and takes over at its first fix). */
    private fun engageBackstop() {
        if (!locationListening || fusedEverFixed || backstopOn || !hasFineLocation()) return
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val raw = rawProviders(lm)
        if (raw.isEmpty()) { Log.w(TAG, "No fused fix yet, and GPS and network location are both off: nothing to fall back on"); return }
        Log.i(TAG, "No fused fix yet: raw ${raw.joinToString("+")} location on as a backstop")
        backstopOn = true
        requestFixes(lm, raw, backstopListener)
    }

    /**
     * Every fix the phone computes, with no distance filter: the requests above skip fixes until you move 5-25 m,
     * so standing still would leave the GPS dot red. Only refreshes the dot; the scan still uses [onFix].
     */
    private val dotListener = LocationListenerCompat {
        if (!it.hasAccuracy()) return@LocationListenerCompat
        if (it.provider == LocationManager.NETWORK_PROVIDER && System.currentTimeMillis() - lastRawGpsAt < RAW_GPS_PREFERRED_MS) return@LocationListenerCompat
        gpsAt = System.currentTimeMillis(); gpsAccuracyM = it.accuracy
    }

    @SuppressLint("MissingPermission") // only called from updateLocationUpdates(), which checks it
    private fun requestDotFixes(lm: LocationManager) {
        gpsStaleMs = if (locationMode >= 1) 10_000L else 60_000L
        if (!lm.allProviders.contains(LocationManager.PASSIVE_PROVIDER)) return
        runCatching { lm.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 1_000L, 0f, dotListener, Looper.getMainLooper()) }
            .onFailure { Log.w(TAG, "Passive location unavailable", it) }
    }

    private fun stopLocationUpdates(lm: LocationManager) {
        locatingHandler.removeCallbacks(backstopCheck)
        runCatching { lm.removeUpdates(dotListener) }
        runCatching { lm.removeUpdates(locationListener) }
        runCatching { lm.removeUpdates(backstopListener) } // backstopOn stays: re-requested with the next mode
        locationListening = false
    }

    private val passWatch = com.rfsentinel.app.limits.PassWatch()

    /**
     * Settings > Passed alerts log: a record each time you drive past a speed or red-light camera, a Waze police report or
     * a Waze mobile speed camera that warned, taken where you were closest to it ([com.rfsentinel.app.limits.PassWatch]).
     * Off by default. Costs a distance per warned spot each fix; the road's limit is the one the other checks already found.
     */
    private fun checkPassed(loc: Location) {
        if (!Prefs.passLog(this)) { passWatch.clear(); return }
        if (!gpsQuality(loc)) return
        val passes = passWatch.onFix(com.rfsentinel.app.alpr.UpcomingAlerts.current(), loc.latitude, loc.longitude,
            if (loc.hasSpeed()) loc.speed else null, System.currentTimeMillis(), { roadLimit(loc) }) { key ->
            // A Waze report knows its street; looked up once, while it is still current.
            if (key.startsWith("waze:")) com.rfsentinel.app.online.WazePolice.current(key.substringAfter(':'))?.report?.street?.trim()?.ifEmpty { null }
            else null
        }
        for (p in passes) {
            val row = com.rfsentinel.app.data.PassedAlertEntity(time = p.time, type = p.target.type.name, limitKmh = p.limit?.kmh,
                limitSource = p.limit?.source?.name, speedKmh = p.speedKmh, lat = p.target.lat, lon = p.target.lon,
                road = p.target.road ?: guidedRoad(), spotKey = p.target.key)
            Log.i("PassLog", "${p.target.type.label} passed ${p.closestM.toInt()} m away at ${p.speedKmh?.toInt()} km/h, " +
                "limit ${p.limit?.kmh} (${p.limit?.source}) (${p.target.key})")
            serviceScope.launch {
                runCatching { com.rfsentinel.app.data.PassLog.record(this@ScanForegroundService, row) }
                    .onFailure { Log.w(TAG, "Passed alerts log: not saved", it) }
            }
        }
    }

    /** The road you are being guided along, while on the route; null otherwise. */
    private fun guidedRoad(): String? {
        if (!com.rfsentinel.app.nav.Navigator.active) return null
        val st = com.rfsentinel.app.nav.Navigator.state ?: return null
        if (st.offM > com.rfsentinel.app.nav.Navigator.OFF_ROUTE_M) return null
        return com.rfsentinel.app.nav.Navigator.route?.steps?.getOrNull(st.stepIndex)?.name?.trim()?.ifEmpty { null }
    }

    /** The ways not to alert you about this: what its category has turned off (Settings › What to detect). */
    private fun alertsOff(category: Category): Set<AlertKind> = Prefs.categoryAlertsOff(this, category)

    // Speed and red-light cameras follow only their own switch (Known cameras > Warn before speed / red-light cameras):
    // the Mapped cameras switch, which defaults to the plate-reader detection category, is for plate readers alone.
    private fun knownAlprActive() = AlprStore.cameras.isNotEmpty() &&
        ((Prefs.mappedCameras(this) && Prefs.knownAlprAlerts(this)) || Prefs.speedCameraAlerts(this))

    private fun wantsAlert(kind: com.rfsentinel.app.alpr.KnownCamera.Kind) =
        if (kind == com.rfsentinel.app.alpr.KnownCamera.Kind.ALPR) Prefs.mappedCameras(this) && Prefs.knownAlprAlerts(this)
        else Prefs.speedCameraAlerts(this)

    /**
     * Warns once (per camera, per 30 minutes) when you're approaching a plate
     * reader (~20 s of travel) or a speed / red-light camera (~30 s) mapped in
     * OpenStreetMap, and getting closer.
     * Runs on the main thread with each location fix; the lookup is a cheap
     * bounding-box filter.
     */
    private val overSpeed = com.rfsentinel.app.limits.OverSpeed()
    @Volatile private var limitsReady = false

    /**
     * Warns when you stay more than the set margin over the posted limit (Settings > Known cameras): NSW's built-in
     * speed zones and school zones, else the route's or the route server's limit. See [com.rfsentinel.app.limits.OverSpeed].
     */
    private fun gpsQuality(loc: Location) =
        loc.provider != LocationManager.NETWORK_PROVIDER && (!loc.hasAccuracy() || loc.accuracy <= 50f)

    /**
     * The posted limit here (built-in NSW zones and school zones, else the route's); where none is found, the last one
     * found, held (the same one the map's sign shows), for the over-speed warning and the close warning's fallback
     * limit alike. The zones load on first use.
     */
    private fun roadLimit(loc: Location): com.rfsentinel.app.limits.RoadLimits.Limit? {
        if (!limitsReady) {
            limitsReady = true
            serviceScope.launch(Dispatchers.IO) { runCatching { com.rfsentinel.app.limits.RoadLimits.prepare(this@ScanForegroundService) } }
        }
        // One lookup a fix: the over-speed, close warning and passed alerts log checks all ask for the same fix's limit.
        if (loc === limitFix) return limitHere
        return runCatching { com.rfsentinel.app.limits.RoadLimits.current(this, loc) }.getOrNull()
            .also { limitFix = loc; limitHere = it }
    }

    /** The fix [roadLimit] last looked up, and its answer. */
    private var limitFix: Location? = null
    private var limitHere: com.rfsentinel.app.limits.RoadLimits.Limit? = null

    private val closeWarning = com.rfsentinel.app.limits.CloseWarning()
    /** A spot the close warning watches is ahead: the GPS gives a fix every second meanwhile. */
    private var closeAhead = false

    /**
     * The loud second warning (Settings > Known cameras): still over the limit ~5 s before a speed or red-light
     * camera, a Waze police report or a school zone that already warned - only the kinds in [sources] (Settings >
     * Slow down siren for; empty while the warning is off). See [com.rfsentinel.app.limits.CloseWarning].
     */
    private fun checkCloseWarning(loc: Location, sources: Set<com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source>) {
        if (sources.isEmpty() || !loc.hasSpeed() || !gpsQuality(loc)) return
        val spots = com.rfsentinel.app.alpr.UpcomingAlerts.current()
        if (spots.none { it.closeFor(sources) }) return
        val now = System.currentTimeMillis()
        val road = roadLimit(loc)
        val (spot, limit) = closeWarning.check(spots, sources, loc.latitude, loc.longitude, loc.speed, road?.kmh,
            Prefs.overSpeedDeltaKmh(this), now) ?: return
        val what = spot.close!!.what
        val kmh = (loc.speed * 3.6f).toInt()
        val d = com.rfsentinel.app.limits.LimitGeo.distanceMetres(loc.latitude, loc.longitude, spot.lat, spot.lon)
        android.util.Log.i("CloseWarning", "$kmh km/h, limit $limit, ${d.toInt()} m before $what (${spot.key})")
        overSpeed.heldOff(now, limit)
        val hit = Hit(Category.ALPR, "Slow down! $what ahead", 95,
            "$kmh km/h where the limit is $limit km/h, ~${com.rfsentinel.app.util.Units.distance(d)} before the ${what.lowercase()}.",
            "Built-in camera list, OpenStreetMap or Waze; limit from the camera, the NSW speed zones or the route")
        NotificationHelper.sendMapAlert(this, "close:" + spot.key, hit, lat = spot.lat, lon = spot.lon)
        com.rfsentinel.app.ui.CenterAlert.show(this, com.rfsentinel.app.ui.CenterAlert.Kind.URGENT, "Slow down!", "$what ahead · limit $limit km/h", spot.lat, spot.lon)
        AlertPlayer.urgent(this, "Slow down! $what", "close:" + spot.key)
    }

    private val schoolWatch = com.rfsentinel.app.limits.SchoolZoneWatch()

    /** A running NSW school zone you're in or about to drive into (Settings > Known cameras > School zone alerts). */
    private fun checkSchoolZone(loc: Location) {
        if (!Prefs.schoolZoneAlerts(this) || !gpsQuality(loc)) return
        if (!limitsReady) roadLimit(loc) // loads the zones
        if (!com.rfsentinel.app.limits.SchoolZones.loaded) return
        val speed = if (loc.hasSpeed()) loc.speed else 0f
        val bearing = if (loc.hasBearing() && speed >= 2f) loc.bearing.toDouble() else null
        val time = com.rfsentinel.app.limits.SchoolZones.localTime(loc.latitude, loc.longitude)
        val e = schoolWatch.check(loc.latitude, loc.longitude, bearing, speed, time, System.currentTimeMillis()) ?: return
        val z = e.zone
        val sz = com.rfsentinel.app.limits.SchoolZones
        val title = (if (e.inside) "School zone" else "School zone ahead") + " · " + z.limitKmh + " km/h"
        val hit = Hit(Category.ALPR, title, 80, sz.now(z, time) + ". " + sz.hours(z) + " on school days.",
            "Transport for NSW school zones (CC BY 4.0)")
        NotificationHelper.sendMapAlert(this, "school:" + z.id, hit, lat = e.lat, lon = e.lon)
        com.rfsentinel.app.ui.CenterAlert.show(this, com.rfsentinel.app.ui.CenterAlert.Kind.SCHOOL, title, sz.now(z, time), if (e.inside) null else e.lat, if (e.inside) null else e.lon)
        // Ahead: it waves on the map, and speeding into it gets the loud close warning if it is on for school zones.
        if (!e.inside) com.rfsentinel.app.alpr.UpcomingAlerts.add("school:" + z.id, e.lat, e.lon,
            close = com.rfsentinel.app.alpr.UpcomingAlerts.Close(com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source.SCHOOL_ZONE, "School zone", z.limitKmh))
        android.util.Log.i("SchoolZone", title)
        AlertPlayer.play(this, com.rfsentinel.app.detect.Tier.STRONG, (if (e.inside) "School zone, " else "School zone ahead, ") + z.limitKmh)
    }

    private fun checkOverSpeed(loc: Location) {
        // GPS-quality fixes only: raw GPS, or fused location (how most phones deliver it) when accurate. A network
        // (WiFi / cell) fix's speed is a guess.
        if (!Prefs.overSpeedAlerts(this) || !loc.hasSpeed() || !gpsQuality(loc)) { overSpeed.reset(); return }
        val limit = roadLimit(loc)
        val kmh = loc.speed * 3.6f
        if (!overSpeed.shouldAlert(kmh, limit?.kmh ?: 0, Prefs.overSpeedDeltaKmh(this), System.currentTimeMillis(),
                Prefs.overSpeedMinKmh(this))) return
        val phrase = com.rfsentinel.app.limits.RoadLimits.phrase(limit!!)
        android.util.Log.i("OverSpeed", "${kmh.toInt()} km/h in a ${limit.kmh} zone: $phrase")
        val hit = Hit(Category.ALPR, "Over the speed limit", 80,
            "${kmh.toInt()} km/h in a ${limit.kmh} km/h ${if (limit.school) "school zone" else "zone"}.",
            "Built-in NSW speed zones (Transport for NSW), school zones, or the route's limit")
        NotificationHelper.sendMapAlert(this, "overspeed", hit, lat = loc.latitude, lon = loc.longitude)
        com.rfsentinel.app.ui.CenterAlert.show(this, com.rfsentinel.app.ui.CenterAlert.Kind.OVERSPEED, "Over the speed limit", null, limitKmh = limit.kmh)
        AlertPlayer.play(this, com.rfsentinel.app.detect.Tier.STRONG, phrase)
    }

    private fun checkKnownAlpr(loc: Location) {
        if (!knownAlprActive()) return
        val now = System.currentTimeMillis()
        val speed = if (loc.hasSpeed()) loc.speed else null
        // Search out to the larger (speed camera) radius, then apply each kind's own.
        val radius = KnownCameras.warnRadius(speed, com.rfsentinel.app.alpr.KnownCamera.Kind.SPEED)
        // Moving (~7 km/h or more): a camera facing across your way watches a cross street, not you.
        val heading = if (loc.hasBearing() && (speed ?: 0f) >= 2f) loc.bearing.toDouble() else null
        val near = KnownCameras.near(AlprStore.cameras, loc.latitude, loc.longitude, radius)
            .filter { (cam, d) ->
                wantsAlert(cam.type) && d <= KnownCameras.warnRadius(speed, cam.type) && KnownCameras.watchesYourWay(cam, heading, com.rfsentinel.app.alpr.CameraDirections.of(this, cam)) &&
                    !com.rfsentinel.app.alpr.IgnoredCameras.contains(this, cam.osmId) // silenced from the map
            }
        val nearIds = near.map { it.first.osmId }.toSet()
        alprLastDistance.keys.retainAll(nearIds)
        alprQuiet.retainAll(nearIds)
        alprHeld.keys.retainAll(nearIds)
        // Your road ahead, worked out only while a camera is near (the map's roads, as for Waze).
        val voiceOnRoad = Prefs.voiceOnlyOnRoad(this)
        val path by lazy { runCatching { camRoad.pathFor(this, loc, radius) }.getOrNull() }
        alprLastAlert.entries.removeAll { now - it.value >= KNOWN_ALPR_REPEAT_MS } // a long drive passes many cameras
        for ((cam, d) in near) {
            val prev = alprLastDistance.put(cam.osmId, d)
            // Only once a second fix shows you getting closer: a camera you just passed
            // (or one near where the scan started) mustn't warn.
            val approaching = prev != null && d < prev - 3
            val key = "alpr:" + cam.osmId
            val close = when (cam.type) {
                com.rfsentinel.app.alpr.KnownCamera.Kind.SPEED -> com.rfsentinel.app.alpr.UpcomingAlerts.Close(com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source.SPEED_CAMERA, "Speed camera", cam.maxspeed)
                com.rfsentinel.app.alpr.KnownCamera.Kind.RED_LIGHT -> com.rfsentinel.app.alpr.UpcomingAlerts.Close(com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source.RED_LIGHT_CAMERA, "Red light camera", cam.maxspeed)
                else -> null
            }
            // Warned quietly while it was off your road: speaks once you're on its road (you turned into it).
            if (cam.osmId in alprQuiet) {
                if (approaching && (cameraOnMyWay(loc, cam, d, path) ?: cameraInCorridor(loc, cam, d)) == true) {
                    alprQuiet.remove(cam.osmId)
                    com.rfsentinel.app.alpr.UpcomingAlerts.setClose(key, close)
                    com.rfsentinel.app.ui.CenterAlert.show(this, com.rfsentinel.app.ui.CenterAlert.Kind.CAMERA, "${cam.label} ahead", cam.maxspeed?.let { "Limit $it km/h" }, cam.lat, cam.lon)
                    AlertPlayer.play(this, com.rfsentinel.app.detect.Tier.STRONG, com.rfsentinel.app.util.Spoken.camera(this, cam), off = alertsOff(Category.ALPR))
                    break
                }
                continue
            }
            if (!approaching || now - (alprLastAlert[cam.osmId] ?: 0L) < KNOWN_ALPR_REPEAT_MS) continue
            // Off your road (a cross street, a parallel road): shown and waving, but not said.
            val onWay = if (!voiceOnRoad) true else cameraOnMyWay(loc, cam, d, path)
            if (onWay == null) {
                // The map's roads along your way haven't arrived: wait a few seconds for them before deciding.
                if (now - alprHeld.getOrPut(cam.osmId) { now } < CAMERA_ROAD_HOLD_MS) continue
            }
            val quiet = onWay == false || (onWay == null && cameraInCorridor(loc, cam, d) == false)
            alprLastAlert[cam.osmId] = now
            val alpr = cam.type == com.rfsentinel.app.alpr.KnownCamera.Kind.ALPR
            val hit = Hit(
                Category.ALPR, if (alpr) "Known plate camera ahead" else "${cam.label} ahead", 80,
                "${cam.label}, ~${com.rfsentinel.app.util.Units.distance(d)} away" + (if (quiet) " (not on your road: not said aloud)" else "") +
                    (cam.operator?.let { ", operated by $it" } ?: "") +
                    (if (com.rfsentinel.app.alpr.BundledCameras.isBundled(cam)) ". From the built-in camera list."
                        else ". Mapped in OpenStreetMap" + (if (alpr) " - it may not broadcast any signal." else ".")),
                if (com.rfsentinel.app.alpr.BundledCameras.isBundled(cam)) com.rfsentinel.app.alpr.BundledCameras.source(cam)
                    else "OpenStreetMap (" + (if (alpr) "surveillance:type=ALPR" else "highway=speed_camera / enforcement") + "), ODbL"
            )
            val off = alertsOff(hit.category)
            NotificationHelper.sendMapAlert(this, "alpr:" + cam.osmId, hit, lat = cam.lat, lon = cam.lon, banner = AlertKind.BANNER !in off)
            if (AlertKind.BANNER !in off) com.rfsentinel.app.ui.CenterAlert.show(this, com.rfsentinel.app.ui.CenterAlert.Kind.CAMERA, if (alpr) "Plate camera ahead" else "${cam.label} ahead",
                if (quiet) "Not on your road" else cam.maxspeed?.let { "Limit $it km/h" }, cam.lat, cam.lon)
            com.rfsentinel.app.alpr.UpcomingAlerts.add(key, cam.lat, cam.lon, close = if (quiet) null else close)
            if (quiet) { alprQuiet += cam.osmId; continue }
            AlertPlayer.play(this, hit.tier, com.rfsentinel.app.util.Spoken.camera(this, cam), off = off)
            break // one warning per fix is enough
        }
    }

    // ---- History & housekeeping -----------------------------------------------

    /**
     * Keeps the CPU awake for one short slice of periodic work (a status
     * update). The lock is never held between slices, so the phone
     * can still deep-sleep.
     */
    private fun holdAwake() {
        runCatching { wakeLock?.acquire(WAKE_SLICE_MS) }
    }

    /** When the passed alerts log last dropped its old records: at the start, then about every [PASS_LOG_PRUNE_MS]. */
    private var passLogPrunedAt = 0L

    /** Settings > Passed alerts log > Keep records for: records older than that go (also after each new record). */
    private suspend fun pruneOldData() {
        passLogPrunedAt = System.currentTimeMillis()
        runCatching { com.rfsentinel.app.data.PassLog.prune(this) }.onFailure { Log.w(TAG, "Passed alerts log: old records not deleted", it) }
    }

    private fun startHousekeeping() {
        housekeepingJob?.cancel()
        housekeepingJob = serviceScope.launch {
            while (isActive) {
                delay(STATUS_INTERVAL_MS)
                holdAwake()
                val text = "Watching for cameras and speed limits" + (com.rfsentinel.app.sdr.SdrRadio.p25Hold?.let { " · holding P25 talkgroup $it" } ?: "")
                NotificationHelper.updateServiceNotification(this@ScanForegroundService, text)
                StatusWidget.updateAll(this@ScanForegroundService)
                if (System.currentTimeMillis() - passLogPrunedAt > PASS_LOG_PRUNE_MS) pruneOldData()
            }
        }
    }

    /**
     * Fake-cell-tower check every 15 s: reads the cells the phone already sees
     * (passive, no extra permission beyond location). Probable signs alert; weak
     * ones only show on the cell screen.
     */
    private fun startCellChecks() {
        cellJob?.cancel()
        if (!Prefs.categoryEnabled(this, Category.CELL_ANOMALY) || !hasFineLocation()) return
        val monitor = cellMonitor ?: CellMonitor(this).also { cellMonitor = it }
        cellJob = serviceScope.launch {
            while (isActive) {
                runCatching { monitor.check() }.getOrNull().orEmpty().forEach { onCellAnomaly(it) }
                checkServingCellChange()
                delay(CELL_CHECK_MS)
            }
        }
    }

    /** Serving cell of the previous check, for the optional "cell tower changed" alert. */
    private var lastServing: com.rfsentinel.app.detect.CellAnalyzer.Cell? = null

    /**
     * Optional (Settings): says so each time the phone moves to another serving cell.
     * A switch while you stand still is the classic sign of a fake tower pulling phones in.
     */
    private fun checkServingCellChange() {
        val serving = CellTowerStore.current.firstOrNull { it.registered && it.cellId != null } ?: return
        val prev = lastServing
        lastServing = serving
        if (prev == null || prev.key == serving.key || !Prefs.cellChangeAlerts(this)) return
        val detail = "Your phone moved from ${prev.rat.label} cell ${prev.cellId} (area ${prev.area ?: "?"}) to " +
            "${serving.rat.label} cell ${serving.cellId} (area ${serving.area ?: "?"})" +
            (serving.operator?.let { " on $it" } ?: "") + (serving.dbm?.let { ", $it dBm" } ?: "") +
            ". Normal while moving; a change while you're parked is worth a look."
        val hit = Hit(Category.CELL_ANOMALY, "Cell tower changed", 30, detail, "Android cell info")
        val off = alertsOff(hit.category)
        NotificationHelper.sendMapAlert(this, "cellchange", hit, com.rfsentinel.app.ui.CellTowersActivity::class.java, banner = AlertKind.BANNER !in off)
        AlertPlayer.play(this, hit.tier, "Cell tower changed", off = off)
    }

    /**
     * A strong two-way radio transmission on a normally quiet public-safety channel, from
     * an RTL-SDR ([com.rfsentinel.app.sdr.RadioWatch]): logged, and an alert when it clears
     * the alert threshold. Only signal strength is known - nothing that was said.
     */
    private fun onRadio(e: com.rfsentinel.app.sdr.RadioWatch.Event) {
        val now = System.currentTimeMillis()
        if (!Prefs.categoryEnabled(this, Category.RADIO)) return
        // The main screen's TETRA bar and its beeps.
        com.rfsentinel.app.sdr.TetraWatch.heard(e, now)
        val tetra = e.tdma && e.band.kind == com.rfsentinel.app.sdr.RadioWatch.Kind.TETRA
        val proximity = com.rfsentinel.app.sdr.RadioWatch.proximity(e.snrDb)
        // Who uses this frequency: a watched frequency's own label, the imported list, or RadioReference.
        val named = com.rfsentinel.app.sdr.FreqNames.lookup(e.freqHz, Prefs.radioMatchKhz(this) * 1000L)
        val name = e.target?.label ?: named?.name
        if (named == null && com.rfsentinel.app.sdr.RadioReference.ready(this)) (lastLocation ?: lastFix)?.let { l ->
            serviceScope.launch { com.rfsentinel.app.sdr.RadioReference.refreshAround(this@ScanForegroundService, l.latitude, l.longitude) }
        }
        val threshold = Prefs.alertThreshold(this, Category.RADIO)
        val trend = com.rfsentinel.app.sdr.RadioLog.observe(e, name, Prefs.radioTrendDb(this), now)
        val cell = e.band.kind == com.rfsentinel.app.sdr.RadioWatch.Kind.CELLULAR_UPLINK
        if (trend != null && e.confidence >= threshold) {
            AlertPlayer.callout(this, (if (cell) "Cellular signal " else "Radio ${spokenMhz(e.freqHz)} ") +
                if (trend == com.rfsentinel.app.sdr.RadioLog.Trend.CLOSER) "getting closer" else "moving away")
        }
        if (e.repeat) return // same channel within 2 minutes: list and trend only, no new log entry or alert
        val near = if (tetra) proximity.lowercase() else when {
            e.snrDb >= com.rfsentinel.app.sdr.RadioWatch.VERY_CLOSE_DB -> "very close"
            e.snrDb >= com.rfsentinel.app.sdr.RadioWatch.CLOSER_DB -> "close"
            else -> "nearby"
        }
        val detail = "A radio transmitted on ${e.mhz} MHz (${e.band.label}), ${e.snrDb} dB above the noise - $near. " +
            (named?.let { "Matches ${"%.4f".format(java.util.Locale.US, it.hz / 1e6)} MHz: ${it.name} (${it.source}). " } ?: "") +
            when (e.band.kind) {
                com.rfsentinel.app.sdr.RadioWatch.Kind.PUBLIC_SAFETY_MOBILE ->
                    "Public-safety radios (police, fire, EMS) transmit on this band; not proof of who it is."
                com.rfsentinel.app.sdr.RadioWatch.Kind.TETRA -> if (e.tdma)
                    "It came in TETRA time-slot bursts: an emergency-services (police, fire, ambulance) TETRA handset or car radio. " +
                        "Encrypted, nothing decoded; not proof of who it is."
                else "Emergency-service TETRA handsets transmit on this band, but this signal had no TETRA time slots; a weak sign on its own."
                com.rfsentinel.app.sdr.RadioWatch.Kind.TARGET -> "One of the frequencies you watch (Settings > RTL-SDR radio)."
                com.rfsentinel.app.sdr.RadioWatch.Kind.CUSTOM -> "A band you added in Settings > RTL-SDR radio."
                else -> (if (e.tdma) "It came in time-slot bursts like a DMR handset's (a P25 Phase 2 radio looks the same). Nothing decoded. " else "") +
                    if (e.p25Nac != null) "" else "Police use this band, but so do businesses, schools and transit; a weak sign on its own."
            } + (e.p25Nac?.let { " It decoded as P25, the digital radio police, fire and EMS use (network access code %03X): a P25 radio, not just any transmitter. Voice not decoded; not proof of who it is.".format(it) } ?: "")
        val cellDetail = "A cellular transmitter is on the air nearby on ${e.mhz} MHz (${e.band.label}), " +
            "${e.snrDb} dB above the quiet level - $near. Something is transmitting on the phone / modem side of an " +
            "LTE band: a phone, but also a vehicle modem, a Cradlepoint-style router or a camera with a SIM. Signal " +
            "strength only, nothing decoded - it can't tell devices or carriers apart. On its own it means little " +
            "(phones are everywhere); it matters most when it travels with you."
        val label = when {
            cell -> "Cellular transmitter nearby (LTE uplink)"
            name != null -> "Radio transmitting: $name"
            tetra -> "TETRA radio transmitting · $proximity"
            e.tdma -> "${e.slots} radio transmitting nearby"
            e.p25Nac != null -> "P25 radio transmitting nearby"
            else -> "Two-way radio transmitting nearby"
        }
        val hit = Hit(Category.RADIO, label, e.confidence, if (cell) cellDetail else detail, when {
            e.tdma -> "SDR signal strength and ${e.slots} burst timing (no decoding)"
            e.p25Nac != null -> "SDR signal strength and a P25 frame header (no voice)"
            else -> "SDR signal strength (no decoding)"
        })
        // Spoken: the frequency (and its name) when that's on, else the short phrase.
        val spoken = when {
            cell -> "Cellular transmitter nearby"
            Prefs.radioSpeakFreq(this) -> (if (e.tdma) "${e.slots} radio " else "Radio ") + spokenMhz(e.freqHz) + (name?.let { ", $it" } ?: "")
            tetra -> "TETRA radio, ${proximity.lowercase()}"
            e.tdma -> "${e.slots} radio nearby"
            e.p25Nac != null -> "P25 radio nearby"
            else -> "Radio transmitting nearby"
        }
        radioAlert(hit, now, "radio:" + e.freqHz, spoken, e.confidence >= threshold)
    }

    /** A radio [hit], alerted when [alert]. [talkgroup]: a P25 alert, which also follows Settings › RTL-SDR radio › Talkgroup alerts. */
    private fun radioAlert(hit: Hit, now: Long, key: String, spoken: String, alert: Boolean, talkgroup: Boolean = false) {
        // Dismissed from the list (swiped left): no alert.
        if (!alert || com.rfsentinel.app.data.AlertMutes.isMuted(this, key, now)) return
        val off = alertsOff(hit.category) + (if (talkgroup) Prefs.p25AlertsOff(this) else emptySet())
        NotificationHelper.sendMapAlert(this, key, hit, banner = AlertKind.BANNER !in off)
        AlertPlayer.play(this, hit.tier, spoken, off = off)
    }

    /** A call started on a P25 talkgroup: reported when it is one you watch (Settings > RTL-SDR radio). */
    private fun onP25Call(tg: Int) {
        if (!Prefs.categoryEnabled(this, Category.RADIO)) return
        checkP25Unusual()
        val watched = com.rfsentinel.app.sdr.P25Log.watched(Prefs.p25Talkgroups(this))
        // A patch: watched when it carries a watched talkgroup.
        val patchOf = if (tg in watched) null else com.rfsentinel.app.sdr.SdrRadio.p25Log.members(tg).firstOrNull { it in watched }
        val name = watched[patchOf ?: tg] ?: return
        val row = com.rfsentinel.app.sdr.SdrRadio.p25Log.rows().firstOrNull { it.tg == tg }
        val called = name.ifEmpty { "talkgroup ${patchOf ?: tg}" }
        val detail = (if (patchOf != null) "A call started on P25 talkgroup $patchOf${if (name.isNotEmpty()) " ($name)" else ""}, one you watch, " +
            "patched with others as supergroup $tg. " else "A call started on P25 talkgroup $tg${if (name.isNotEmpty()) " ($name)" else ""}, one you watch. ") +
            (row?.lastSource?.let { "Radio $it keyed up. " } ?: "") +
            (if (row?.emergency == true) "Marked as an emergency call. " else "") +
            (if (row?.encrypted == true) "Encrypted. " else "") +
            "Heard on the site's control channel: the radios may be anywhere the site covers, not necessarily near you."
        val hit = Hit(Category.RADIO, "Talkgroup active: $called", P25_CONFIDENCE, detail, "P25 control channel (signalling only, no voice)")
        radioAlert(hit, System.currentTimeMillis(), "p25:$tg", "Talkgroup $called active",
            P25_CONFIDENCE >= Prefs.alertThreshold(this, Category.RADIO), talkgroup = true)
    }

    private val pagerAlertAt = HashMap<String, Long>()

    /**
     * A page matching the watch list (Settings > RTL-SDR radio). Its text stays out of
     * the alert log: pages are memory only. Paging networks repeat a page, so one watch alerts once per [PAGER_ALERT_GAP_MS].
     */
    private fun onPagerPage(page: com.rfsentinel.app.sdr.PagerLog.Page) {
        if (!Prefs.categoryEnabled(this, Category.RADIO)) return
        val rules = com.rfsentinel.app.sdr.PagerRules
        val watch = rules.match(rules.watches(Prefs.pagerWatch(this)), page) ?: return
        val key = "pager:" + (watch.capcode ?: watch.words)
        val now = System.currentTimeMillis()
        if (now - (pagerAlertAt[key] ?: 0L) < PAGER_ALERT_GAP_MS) return
        if (P25_CONFIDENCE < Prefs.alertThreshold(this, Category.RADIO) || com.rfsentinel.app.data.AlertMutes.isMuted(this, key, now)) return
        pagerAlertAt[key] = now
        val called = watch.name.ifEmpty { "capcode ${watch.capcode}" }
        val hit = Hit(Category.RADIO, "Pager watch: $called", P25_CONFIDENCE,
            "A page matched your watch. Read it in Tools › Pager messages.", "Pager messages")
        val off = alertsOff(hit.category) + Prefs.pagerAlertsOff(this)
        NotificationHelper.sendMapAlert(this, key, hit, com.rfsentinel.app.ui.PagerActivity::class.java, banner = AlertKind.BANNER !in off,
            shown = page.text.takeIf { it.isNotEmpty() && Prefs.pagerAlertText(this) })
        AlertPlayer.play(this, hit.tier, "Pager watch $called", off = off)
    }

    /** A call's radio heard strongly on the site's input: it is keying up close to you. */
    private fun onP25Input(call: com.rfsentinel.app.sdr.P25History.Call, hz: Long, snr: Int) {
        if (!Prefs.categoryEnabled(this, Category.RADIO)) return
        val now = System.currentTimeMillis()
        val min = Prefs.radioMinSnr(this)
        val confidence = p25InputConfidence(snr, min)
        val name = call.tg?.let { com.rfsentinel.app.sdr.P25Log.watched(Prefs.p25Talkgroups(this))[it]?.ifEmpty { null } }
        val called = name ?: call.tg?.let { "talkgroup $it" } ?: "a private call"
        val near = when { snr >= 40 -> "very close"; snr >= 30 -> "close"; else -> "nearby" }
        val mhz = "%.4f".format(java.util.Locale.US, hz / 1e6)
        val detail = "Radio ${call.source} keyed up on $called and was heard on the site's input ($mhz MHz), $snr dB above the " +
            "noise - $near. On the input only radios transmit, so this one is near you, not just somewhere the site covers." +
            (if (call.emergency) " Marked as an emergency call." else "") + (if (call.encrypted) " Encrypted." else "")
        val hit = Hit(Category.RADIO, "P25 radio keyed up $near: $called", confidence, detail,
            "P25 control channel grant + SDR signal strength on the input (no voice)")
        radioAlert(hit, now, "p25in:${call.tg ?: call.target}",
            "Radio keyed up $near, $called", confidence >= Prefs.alertThreshold(this, Category.RADIO), talkgroup = true)
    }

    private val p25NearbyAt = HashMap<Int, Long>()

    /**
     * A radio heard calling the site on the control channel's input with nobody talking (switched on, changing talkgroup,
     * status or data): strong enough to be near you. One report per radio per [P25_NEARBY_GAP_MS].
     */
    private fun onP25Nearby(msg: com.rfsentinel.app.sdr.P25Tsbk.Inbound, snr: Int, tg: Int?) {
        if (!Prefs.categoryEnabled(this, Category.RADIO)) return
        val now = System.currentTimeMillis()
        if (now - (p25NearbyAt[msg.radio] ?: 0L) < P25_NEARBY_GAP_MS) return
        p25NearbyAt[msg.radio] = now
        if (p25NearbyAt.size > 500) p25NearbyAt.entries.removeAll { now - it.value >= P25_NEARBY_GAP_MS }
        val min = Prefs.radioMinSnr(this)
        val confidence = p25InputConfidence(snr, min)
        val name = tg?.let { com.rfsentinel.app.sdr.P25Log.watched(Prefs.p25Talkgroups(this))[it]?.ifEmpty { null } }
        val on = name ?: tg?.let { "talkgroup $it" }
        val near = when { snr >= 40 -> "very close"; snr >= 30 -> "close"; else -> "nearby" }
        val detail = "Radio ${msg.radio} sent the site a ${msg.kind}, heard on the control channel's input $snr dB above the noise - $near. " +
            "Nobody was talking: radios send these on their own (switching on, changing talkgroup, status, data). On the input " +
            "only radios transmit, so this one is near you." + (on?.let { " Its talkgroup: $it." } ?: "")
        val hit = Hit(Category.RADIO, "P25 radio $near" + (on?.let { ": $it" } ?: ""), confidence, detail,
            "P25 control channel input + SDR signal strength (no voice)")
        radioAlert(hit, now, "p25radio:${msg.radio}",
            "P25 radio $near", confidence >= Prefs.alertThreshold(this, Category.RADIO), talkgroup = true)
    }

    /** Tire sensors heard along your way (memory only). */
    private val tpmsFollow = PlaceFollow()
    private var tpmsAlertAt = 0L

    /**
     * A tire-pressure sensor: the same one heard with you at three places or more is a car
     * following you. The first ones ever to do that are your own car's, learned for [TPMS_LEARN_MS] and never alerted
     * (Settings › RTL-SDR radio › Forget my car's tire sensors to learn again).
     */
    private fun onTpms(r: com.rfsentinel.app.sdr.Tpms.Reading) {
        if (!Prefs.categoryEnabled(this, Category.RADIO)) return
        val loc = lastLocation ?: lastFix ?: return
        val now = System.currentTimeMillis()
        val key = "tpms:" + r.key
        tpmsFollow.heard(key, now, loc.latitude, loc.longitude)
        if (!Prefs.followerAlerts(this) || key in Prefs.tpmsOwn(this)) return
        val followMs = Prefs.followMinMinutes(this) * 60_000L
        val followM = Prefs.followMinMeters(this).toDouble()
        if (tpmsFollow.places(key, followMs, followM) > 0)
            com.rfsentinel.app.sdr.SdrRadio.activity(com.rfsentinel.app.sdr.SdrRadio.Mode.TPMS)
        if (!tpmsFollow.follower(key, now, followMs, followM)) return
        val learning = Prefs.tpmsLearnAt(this)
        if (learning == 0L || now - learning < TPMS_LEARN_MS) {
            if (learning == 0L) Prefs.setTpmsLearnAt(this, now)
            Prefs.addTpmsOwn(this, key)
            com.rfsentinel.app.util.HwLogs.sdr.log("tire sensors: one more learned as your car's (${Prefs.tpmsOwn(this).size} in all)")
            return
        }
        val places = tpmsFollow.places(key, followMs, followM)
        val detail = "The same tire-pressure sensor (${r.protocol}, ID ${r.id}) was heard with you at $places places over the last " +
            "${Prefs.followMinMinutes(this)}+ minutes: the car it is on has been travelling with you. Every car's wheels send a fixed " +
            "ID while driving, whatever its driver's phone does. Could also be a car going the same way in traffic." +
            (r.kpa?.let { " Tire: %.0f kPa".format(java.util.Locale.US, it) + (r.tempC?.let { t -> ", %.0f °C.".format(java.util.Locale.US, t) } ?: ".") } ?: "")
        val hit = Hit(Category.RADIO, "Vehicle following you (tire sensor)", TPMS_CONFIDENCE, detail, "SDR tire-pressure sensor ID (315 / 433 MHz)")
        val alert = TPMS_CONFIDENCE >= Prefs.alertThreshold(this, Category.RADIO) && now - tpmsAlertAt >= TPMS_ALERT_GAP_MS
        if (alert) tpmsAlertAt = now
        radioAlert(hit, now, key, "Vehicle following you", alert)
    }

    private var p25UnusualAt = 0L
    private val p25UnusualAlerted = HashMap<Int, Long>()

    /** Every few minutes while calls come in: talkgroups much busier than usual for the hour (Settings › RTL-SDR radio). */
    private fun checkP25Unusual() {
        val now = System.currentTimeMillis()
        if (!Prefs.p25Unusual(this) || Prefs.p25LogDays(this) == 0 || now - p25UnusualAt < P25_UNUSUAL_CHECK_MS) return
        p25UnusualAt = now
        serviceScope.launch(kotlinx.coroutines.Dispatchers.IO) {
            val found = com.rfsentinel.app.sdr.P25History.unusual(com.rfsentinel.app.sdr.P25History.read(this@ScanForegroundService), now)
            if (found.isNotEmpty()) pipeline.post { found.forEach { onP25Unusual(it, now) } }
        }
    }

    private fun onP25Unusual(u: com.rfsentinel.app.sdr.P25History.Unusual, now: Long) {
        if (now - (p25UnusualAlerted[u.tg] ?: 0L) < P25_UNUSUAL_AGAIN_MS) return
        p25UnusualAlerted[u.tg] = now
        val name = com.rfsentinel.app.sdr.P25Log.watched(Prefs.p25Talkgroups(this))[u.tg]?.ifEmpty { null }
        val called = name ?: "talkgroup ${u.tg}"
        val detail = "P25 talkgroup ${u.tg}${name?.let { " ($it)" }.orEmpty()}: ${u.recent} calls in the last hour" +
            (if (u.new) ", never heard before in ${u.days} days of log. "
            else String.format(java.util.Locale.US, ", against %.1f on average at this hour over the last %d days. ", u.usual, u.days)) +
            "Busier than usual can mean an incident, an event or a planned operation. Heard on the site's control channel: " +
            "the radios may be anywhere the site covers."
        val hit = Hit(Category.RADIO, "Unusual activity: $called", P25_UNUSUAL_CONFIDENCE, detail, "P25 call log (signalling only, no voice)")
        radioAlert(hit, now, "p25u:${u.tg}", "Unusual activity on $called",
            P25_UNUSUAL_CONFIDENCE >= Prefs.alertThreshold(this, Category.RADIO), talkgroup = true)
    }

    /** "154.43" for 154.430 MHz: three decimals, trailing zeros dropped, read well by the voice. */
    private fun spokenMhz(hz: Long): String =
        "%.3f".format(java.util.Locale.US, hz / 1e6).trimEnd('0').trimEnd('.')

    /** Police aircraft (ADS-B) and Waze reports: internet sources, both off by default. */
    private val onlineWatchLazy = lazy {
        com.rfsentinel.app.online.OnlineWatch(this, serviceScope, { lastLocation ?: lastFix },
            onCallout = { text -> pipeline.post {
                // Waze "getting closer" call-outs follow the category's Voice chip too.
                if (AlertKind.VOICE !in alertsOff(Category.POLICE_REPORT)) AlertPlayer.callout(this, text)
            } }) { alert ->
            pipeline.post { onOnlineHit(alert) }
        }
    }
    private val onlineWatch by onlineWatchLazy

    private fun onlineActive() = Prefs.categoryEnabled(this, Category.AIRCRAFT) ||
        (Prefs.categoryEnabled(this, Category.POLICE_REPORT) && Prefs.wazeReady(this))

    /**
     * A police aircraft overhead or a Waze report: an alert above the threshold. What the alert does depends on its
     * level (sound and voice, a notification only, or nothing beyond the list and map).
     */
    private fun onOnlineHit(alert: com.rfsentinel.app.online.OnlineWatch.Alert) {
        val hit = alert.hit
        if (!Prefs.categoryEnabled(this, hit.category)) return
        val now = System.currentTimeMillis()
        // An aircraft or Waze report hidden from the list (swiped left): no alert.
        if (alert.level != com.rfsentinel.app.online.WazePolice.Level.LOG &&
            // A circling aircraft you asked to hear about (Settings) alerts below the threshold: it's never strong.
            (hit.confidence >= Prefs.alertThreshold(this, hit.category) || hit.label == com.rfsentinel.app.online.PoliceAircraft.CIRCLING) &&
            !com.rfsentinel.app.data.AlertMutes.isMuted(this, alert.key, now)) {
            val off = alertsOff(hit.category)
            NotificationHelper.sendMapAlert(this, alert.key, hit, lat = alert.lat, lon = alert.lon, online = alert.key,
                banner = AlertKind.BANNER !in off)
            // A Waze report ahead waves on the map until you pass it (aircraft move: no).
            if (hit.category != Category.AIRCRAFT) com.rfsentinel.app.alpr.UpcomingAlerts.add(alert.key, alert.lat, alert.lon)
            if (alert.key.startsWith("waze:") && AlertKind.BANNER !in off) {
                val type = com.rfsentinel.app.online.WazePolice.Type.ofHit(hit)
                val what = hit.label.substringBefore(" reported on Waze")
                val sub = hit.label.substringAfter(" reported on Waze", "").trim().removePrefix("(").removeSuffix(")").trim()
                com.rfsentinel.app.ui.CenterAlert.show(this, if (type == com.rfsentinel.app.online.WazePolice.Type.POLICE) com.rfsentinel.app.ui.CenterAlert.Kind.POLICE else com.rfsentinel.app.ui.CenterAlert.Kind.WAZE,
                    "$what ahead", listOfNotNull(sub.ifBlank { null }, if (alert.offRoad) "Not on your road" else null).joinToString(" · ").ifBlank { null },
                    alert.lat, alert.lon)
            }
            if (alert.level == com.rfsentinel.app.online.WazePolice.Level.LOUD) {
                AlertPlayer.play(this, hit.tier, alert.spoken ?: com.rfsentinel.app.util.Spoken.shortWord(hit), off = off)
            }
        }
    }

    private var gnssWatching = false
    private val gnssListener: (com.rfsentinel.app.detect.GnssAnalyzer.Anomaly) -> Unit = { a -> pipeline.post { onGnssAnomaly(a) } }

    /**
     * GPS / Galileo / GLONASS / BeiDou jamming and spoofing signs ([GnssWatch]): heard
     * whenever GPS is on (map, camera warnings); it doesn't turn GPS on itself.
     */
    private fun startGnssChecks() {
        val want = Prefs.categoryEnabled(this, Category.GNSS) && hasFineLocation()
        if (want && !gnssWatching) { GnssWatch.start(this, gnssListener); gnssWatching = true }
        else if (!want && gnssWatching) { GnssWatch.stop(this, gnssListener); gnssWatching = false }
    }

    private fun onGnssAnomaly(a: com.rfsentinel.app.detect.GnssAnalyzer.Anomaly) {
        if (!Prefs.categoryEnabled(this, Category.GNSS)) return
        val hit = Hit(Category.GNSS, a.title, a.confidence, a.detail, "Phone satellite receiver (heuristic, not proof)")
        if (a.confidence >= Prefs.alertThreshold(this, hit.category)) {
            val off = alertsOff(hit.category)
            NotificationHelper.sendMapAlert(this, "gnss:" + a.key, hit, com.rfsentinel.app.ui.GnssActivity::class.java, banner = AlertKind.BANNER !in off)
            AlertPlayer.play(this, hit.tier, a.title, off = off)
        }
    }

    private fun onCellAnomaly(a: com.rfsentinel.app.detect.CellAnalyzer.Anomaly) {
        val now = System.currentTimeMillis()
        if (now - (lastCellAlert[a.key] ?: 0L) < CELL_REPEAT_MS) return
        lastCellAlert[a.key] = now
        CellMonitor.lastAnomaly = now to a
        val hit = Hit(Category.CELL_ANOMALY, a.title, a.confidence, a.detail, "Android cell info (heuristic, not proof)")
        if (a.confidence >= Prefs.alertThreshold(this, hit.category)) {
            val off = alertsOff(hit.category)
            NotificationHelper.sendMapAlert(this, "cell:" + a.key, hit, com.rfsentinel.app.ui.CellTowersActivity::class.java, banner = AlertKind.BANNER !in off)
            AlertPlayer.play(this, hit.tier, "Cell network warning", off = off)
        }
    }

    /**
     * Radar-detector beeps, like a Geiger counter: while a TETRA radio was heard in the last seconds, ticks faster as
     * it gets stronger.
     */
    private fun startRadarBeep() {
        radarJob?.cancel()
        radarJob = serviceScope.launch {
            while (isActive) {
                val ctx = this@ScanForegroundService
                val now = System.currentTimeMillis()
                val tetra = com.rfsentinel.app.sdr.TetraWatch.heard?.takeIf {
                    now - it.at < com.rfsentinel.app.sdr.TetraWatch.HOLD_MS && Prefs.radioTetraBeep(ctx) &&
                        Prefs.categoryEnabled(ctx, Category.RADIO) &&
                        AlertKind.BEEP !in alertsOff(Category.RADIO)
                }
                if (tetra != null) {
                    AlertPlayer.tick(ctx)
                    delay(com.rfsentinel.app.util.Beeper.tickIntervalMs(com.rfsentinel.app.sdr.TetraWatch.beepRssi(tetra.snr)))
                } else delay(1_000L)
            }
        }
    }

    /**
     * Keeps the floating threat bubble and the floating mini map in sync (hidden while
     * our own screens are visible).
     */
    private fun startBubble() {
        bubbleJob?.cancel()
        val bubble = Prefs.threatBubble(this); val miniMap = Prefs.floatingMap(this)
        if (!bubble) com.rfsentinel.app.ui.ThreatBubble.hide(this)
        if (!miniMap) com.rfsentinel.app.ui.FloatingMap.hide(this)
        if (!bubble && !miniMap) return
        bubbleJob = serviceScope.launch {
            while (isActive) {
                val ctx = this@ScanForegroundService
                if (RFSentinelApp.inForeground || !com.rfsentinel.app.ui.ThreatBubble.canShow(ctx)) {
                    com.rfsentinel.app.ui.ThreatBubble.hide(ctx)
                    com.rfsentinel.app.ui.FloatingMap.hide(ctx)
                } else {
                    val cellWarning = CellMonitor.lastAnomaly?.takeIf { System.currentTimeMillis() - it.first < 15 * 60_000L }
                    val level = if (cellWarning != null) com.rfsentinel.app.ui.ThreatBubble.Level.PROBABLE
                        else com.rfsentinel.app.ui.ThreatBubble.Level.CLEAR
                    if (Prefs.threatBubble(ctx)) com.rfsentinel.app.ui.ThreatBubble.update(ctx, level)
                    else com.rfsentinel.app.ui.ThreatBubble.hide(ctx)
                    if (Prefs.floatingMap(ctx)) {
                        // Known cameras within ~5 km, when the map shows them.
                        val fix = lastFix
                        val cams = if (fix == null || !Prefs.showKnownAlpr(ctx)) emptyList() else
                            com.rfsentinel.app.alpr.AlprStore.cameras.asSequence()
                                .filter { kotlin.math.abs(it.lat - fix.latitude) < 0.045 && kotlin.math.abs(it.lon - fix.longitude) < 0.065 }
                                .take(400)
                                .map { com.rfsentinel.app.ui.FloatingMap.Cam(it.lat, it.lon, it.type,
                                    com.rfsentinel.app.alpr.IgnoredCameras.contains(ctx, it.osmId)) }
                                .toList()
                        com.rfsentinel.app.ui.FloatingMap.update(ctx, level, fix, cams)
                    } else com.rfsentinel.app.ui.FloatingMap.hide(ctx)
                }
                delay(2_000)
            }
        }
    }

    private fun refreshTile() {
        TileService.requestListeningState(this, ComponentName(this, ScanTileService::class.java))
    }

    override fun onDestroy() {
        com.rfsentinel.app.alpr.UpcomingAlerts.clear()
        com.rfsentinel.app.sdr.SdrRadio.stop(this)
        // Its hooks point into this service: cleared, so a stopped scan isn't kept in memory by them.
        com.rfsentinel.app.sdr.SdrRadio.onAircraft = null
        com.rfsentinel.app.sdr.SdrRadio.onPagerPage = null
        com.rfsentinel.app.sdr.SdrRadio.location = null
        if (gnssWatching) { GnssWatch.stop(this, gnssListener); gnssWatching = false }
        if (onlineWatchLazy.isInitialized()) onlineWatch.stop() // not built just to be stopped
        if (locationListening) stopLocationUpdates(getSystemService(LOCATION_SERVICE) as LocationManager)
        serviceScope.cancel()
        pipelineThread.quitSafely()
        cellMonitor?.close()
        com.rfsentinel.app.ui.ThreatBubble.hide(this)
        com.rfsentinel.app.ui.FloatingMap.hide(this)
        wakeLock?.let { if (it.isHeld) it.release() }
        Prefs.setStartedByCar(this, false)
        lastFix = null // only true while scanning: kept, it would pass for your position hours later
        isRunning = false
        refreshTile()
        StatusWidget.updateAll(this)
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
