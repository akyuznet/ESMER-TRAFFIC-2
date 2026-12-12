package com.rfsentinel.app

import android.content.Intent
import android.os.Bundle
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.rfsentinel.app.databinding.ActivityMainBinding
import com.rfsentinel.app.service.ScanForegroundService
import com.rfsentinel.app.settings.SettingsActivity
import com.rfsentinel.app.ui.DetectionLogActivity
import com.rfsentinel.app.ui.MapFragment
import com.rfsentinel.app.util.Exporter
import com.rfsentinel.app.util.Permissions
import com.rfsentinel.app.util.Prefs
import com.rfsentinel.app.util.applySystemBarInsets
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The home screen: the live map, with Start / Stop, the status line and the warning banner above it. */
class MainActivity : AppCompatActivity() {

    companion object {
        /** Under this height (half of a split screen) Start / Stop moves to a side rail, as in landscape. */
        private const val SHORT_WINDOW_DP = 560
        /** Alerts hidden with the banner's X: a new one, or one coming back, shows the banner again. */
        private var closedAlerts = emptySet<String>()
        // The speaker's long-press menu: after the snooze lengths (their indexes).
        private const val MUTE_ITEM = 1000
        private const val SOUND_ITEM = 1001
        /** Location off: no GPS fix, so no camera or speed warnings. Tapping the warning opens the setting. */
        private const val LOCATION_OFF = "Location is off, so camera and speed warnings can't work. Tap to turn it on"
        private const val REFRESH_MS = 1_000L
        private const val WEAK_COLOR = 0xFFB26A00.toInt()
        private const val MAP_TAG = "main_map"
    }

    private lateinit var binding: ActivityMainBinding
    /** The visual style's status: warning chip and hardware strip (Settings > Appearance). */
    private val statusPanel by lazy { com.rfsentinel.app.ui.StatusPanel(this) }
    private var demoMode = false

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        // Only the required set gates scanning; a denied notification permission
        // just means alerts show in-app and via sound only.
        if (Permissions.missingRequired(this).isEmpty()) {
            startScanning()
        } else {
            binding.statusText.text = "Location permission is required to scan"
            // Denied for good: Android no longer shows its prompt, so Start alone would do nothing.
            if (Permissions.missingRequired(this).any { !shouldShowRequestPermissionRationale(it) }) askForAppSettings()
        }
    }

    /** The only way left to grant a refused permission: the app's page in Android's settings. */
    private fun askForAppSettings() {
        com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
            .setTitle("Permission needed to scan")
            .setMessage("ESMER TRAFFIC needs Location (precise) to scan, and Android won't ask again. " +
                "Open the app's settings, then Permissions, and allow it.")
            .setPositiveButton("Open app settings") { _, _ ->
                runCatching {
                    startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        android.net.Uri.fromParts("package", packageName, null)))
                }
            }
            .setNegativeButton("Not now", null)
            .show()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        railMode = resources.configuration.let {
            it.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE || it.screenHeightDp < SHORT_WINDOW_DP
        }
        // Styled themes: the title bar sits over the content with a soft fade.
        val tucked = hasThemeHeader() && !railMode
        if (tucked) supportRequestWindowFeature(androidx.appcompat.app.AppCompatDelegate.FEATURE_SUPPORT_ACTION_BAR_OVERLAY)
        // The side rail brings its own small toolbar instead of the title bar.
        if (railMode) supportRequestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)
        if (railMode) sideRail()
        binding.root.applySystemBarInsets()
        if (tucked) supportActionBar?.apply {
            // A soft dark fade keeps the title and icons readable over the art.
            setBackgroundDrawable(android.graphics.drawable.GradientDrawable(android.graphics.drawable.GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0xD9000000.toInt(), 0x80000000.toInt(), 0x00000000)))
            elevation = 0f
        }
        com.rfsentinel.app.ui.ThemeManager.appTitle(this)?.let { title = it }
        (binding.statusText.parent as android.view.ViewGroup).let { p ->
            p.addView(statusPanel.root, p.indexOfChild(binding.statusText) + 1)
        }
        frameMap()
        // The app closed while the map was starting last time: the map tries OpenGL instead of Vulkan (and says so).
        // The main screen always opens on the map, whatever happened before.
        val mapRecovery = com.rfsentinel.app.ui.MapSafety.recover(this)
        if (mapRecovery == com.rfsentinel.app.ui.MapSafety.Recovery.OPENGL) binding.root.post { if (!isFinishing && !isDestroyed) com.rfsentinel.app.ui.MapSafetyUi.tell(this, mapRecovery) }
        showMap()

        binding.startStopButton.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or, _ -> if (r - l != or - ol) fitStartButton() }
        binding.startStopButton.setOnClickListener {
            it.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY)
            if (ScanForegroundService.isRunning) stopScanning() else requestPermissionsAndStart()
        }
        // Start / Stop goes in the title bar (its row goes too), or stays in the side rail.
        if (!railMode) { startButtonInTitleBar(); binding.controlRow.visibility = View.GONE }

        // Debug builds only: inner screens adb can't open directly (not exported), for emulator tests.
        // --es open waterfall: the Radio waterfall on a made-up SDR (see WaterfallDemo); radio_settings, p25, pager, voice.
        if (BuildConfig.DEBUG) when (intent.getStringExtra("open")) {
            "waterfall" -> startActivity(android.content.Intent(this, com.rfsentinel.app.ui.WaterfallActivity::class.java).putExtra("demo", true))
            "radio_settings" -> com.rfsentinel.app.settings.SettingsActivity.openRadio(this)
            "p25" -> startActivity(android.content.Intent(this, com.rfsentinel.app.ui.P25Activity::class.java))
            "pager" -> startActivity(android.content.Intent(this, com.rfsentinel.app.ui.PagerActivity::class.java))
            "voice" -> com.rfsentinel.app.ui.VoiceHistory.show(this)
        }
        // Debug builds only: made-up alerts and aircraft for screenshots (see DemoData).
        if (BuildConfig.DEBUG && intent.getBooleanExtra("demo", false)) {
            demoMode = true
            // So the Android Auto screens show the demo as a running scan too.
            ScanForegroundService.isRunning = true
            val demoLat = intent.getFloatExtra("lat", Float.NaN)
            val demoLon = intent.getFloatExtra("lon", Float.NaN)
            if (!demoLat.isNaN() && !demoLon.isNaN()) {
                com.rfsentinel.app.ui.DemoData.fakeLocation = android.location.Location("demo").apply {
                    latitude = demoLat.toDouble(); longitude = demoLon.toDouble(); accuracy = 5f
                    time = System.currentTimeMillis(); elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                }
            }
            val anchor = com.rfsentinel.app.ui.DemoData.fakeLocation?.let { it.latitude to it.longitude } ?: runCatching {
                @Suppress("MissingPermission")
                (getSystemService(LOCATION_SERVICE) as android.location.LocationManager)
                    .getLastKnownLocation(android.location.LocationManager.GPS_PROVIDER)
                    ?.let { it.latitude to it.longitude }
            }.getOrNull()
            lifecycleScope.launch(kotlinx.coroutines.Dispatchers.Default) {
                com.rfsentinel.app.ui.DemoData.seedAlerts(this@MainActivity, anchor)
                anchor?.let { com.rfsentinel.app.ui.DemoData.seedHistory(this@MainActivity, it) }
            }
            // Made-up aircraft drifting around, for the map.
            lifecycleScope.launch {
                while (true) {
                    com.rfsentinel.app.online.PoliceAircraft.latest = com.rfsentinel.app.ui.DemoData.aircraft(anchor ?: (0.0 to 0.0))
                    com.rfsentinel.app.online.PoliceAircraft.latestAt = System.currentTimeMillis()
                    kotlinx.coroutines.delay(2_000L)
                }
            }
            // --ez demo_alert true: a made-up alert every 12 s, for the alert card on the full screen map.
            if (intent.getBooleanExtra("demo_alert", false)) lifecycleScope.launch {
                while (true) { kotlinx.coroutines.delay(12_000L); com.rfsentinel.app.ui.DemoData.publishSampleAlert(com.rfsentinel.app.ui.DemoData.fakeLocation?.let { it.latitude to it.longitude }) }
            }
        }
        observeAlerts()
        showTetraBar()
        updateStatus()
        // Only on a real fresh start - a theme change recreates this screen too.
        if (savedInstanceState == null && !Prefs.onboardingDone(this)) showOnboarding()
        // Settings > Auto-start > When the app opens. Only on a fresh open (not a rotation or theme change), so a scan
        // stopped by hand stays stopped while the app is open.
        if (savedInstanceState == null) maybeStartOnOpen()

        if (savedInstanceState == null) com.rfsentinel.app.util.CrashLog.offerAfterCrash(this)
    }

    override fun onResume() {
        super.onResume()
        // Landscape (not split screen): the map gets the status and gesture bars' height; a swipe from the edge shows them for a moment.
        if (resources.configuration.orientation == android.content.res.Configuration.ORIENTATION_LANDSCAPE && !isInMultiWindowMode)
            androidx.core.view.WindowCompat.getInsetsController(window, window.decorView).apply {
                systemBarsBehavior = androidx.core.view.WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                hide(androidx.core.view.WindowInsetsCompat.Type.systemBars())
            }
        updateStatus()
        // Every time the app comes to the front (this screen can stay alive for days): Settings > Check for updates on app open.
        // The FOSS build first asks whether it may fetch the known cameras on its own.
        if (Prefs.onboardingDone(this)) com.rfsentinel.app.util.CameraQuestion.askIfNeeded(this) {
            com.rfsentinel.app.util.UpdateChecker.checkOnStartup(this)
        }
    }

    /** True for a styled theme's wordmark or a custom theme's banner: the title bar then sits over the content. */
    private fun hasThemeHeader(): Boolean {
        val theme = com.rfsentinel.app.ui.ThemeManager.current(this)
        return com.rfsentinel.app.ui.ThemeManager.headerStyle(this) != null ||
            (theme == com.rfsentinel.app.ui.ThemeManager.AppTheme.CUSTOM && com.rfsentinel.app.ui.ThemeManager.hasBanner(this))
    }

    /** The map's frame: rounded corners and a thin line in the theme highlight. */
    private fun frameMap() {
        val d = resources.displayMetrics.density
        val radius = 16f * d
        binding.mapPane.outlineProvider = object : android.view.ViewOutlineProvider() {
            override fun getOutline(view: View, outline: android.graphics.Outline) = outline.setRoundRect(0, 0, view.width, view.height, radius)
        }
        binding.mapPane.clipToOutline = true
        binding.mapPane.foreground = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = radius
            setStroke((2 * d).toInt(), com.rfsentinel.app.ui.ChipStyle.accent(this@MainActivity).first)
        }
    }

    /** The full map ([MapFragment]: every layer, button and menu of the map screen). The main screen is always the map. */
    private fun showMap() {
        val fm = supportFragmentManager
        if (fm.findFragmentByTag(MAP_TAG) == null) {
            fm.beginTransaction()
                .replace(binding.previewMapHolder.id, MapFragment.create(Bundle().apply { putBoolean(MapFragment.ARG_EMBEDDED, true) }), MAP_TAG)
                .commitAllowingStateLoss()
        }
    }

    private var shownRunning: Boolean? = null

    private fun updateStatus() {
        val running = ScanForegroundService.isRunning || demoMode
        if (shownRunning != running) {
            shownRunning = running
            // Start: theme highlight with a play icon; Stop: red with a stop icon.
            val (accent, onAccent) = com.rfsentinel.app.ui.ChipStyle.accent(this)
            val red = com.rfsentinel.app.ui.ThemeManager.ink(this, 0xFFB3261E.toInt())
            binding.startStopButton.contentDescription = if (running) "Stop scanning" else "Start scanning"
            fitStartButton()
            binding.startStopButton.backgroundTintList = android.content.res.ColorStateList.valueOf(if (running) red else accent)
            val fg = if (running) 0xFFFFFFFF.toInt() else onAccent
            binding.startStopButton.setTextColor(fg)
            binding.startStopButton.iconTint = android.content.res.ColorStateList.valueOf(fg)
        }
        val visual = com.rfsentinel.app.ui.VisualMode.on(this, com.rfsentinel.app.ui.VisualMode.Screen.STATUS)
        binding.statusText.visibility = if (visual) View.GONE else View.VISIBLE
        statusPanel.root.visibility = if (visual) View.VISIBLE else View.GONE
        if (visual) {
            val now = System.currentTimeMillis()
            val locationOff = running && !locationOn() && !demoMode
            val warning = when {
                locationOff -> LOCATION_OFF
                else -> com.rfsentinel.app.service.CellMonitor.lastAnomaly?.takeIf { now - it.first < 15 * 60_000L }?.second?.title
            }
            val hardware = if (!running) emptyList() else listOfNotNull(
                com.rfsentinel.app.sdr.SdrRadio.status.takeIf { it.isNotBlank() }?.let {
                    // One counter for every scan (only the one whose turn it is grows), so a change of turn isn't a jump.
                    com.rfsentinel.app.ui.StatusPanel.Hardware(it, {
                        com.rfsentinel.app.sdr.SdrRadio.run { adsbMessages + p25Messages + pagerLog.total + tpmsMessages }
                    }, " msg/s", phase = { com.rfsentinel.app.sdr.SdrRadio.mode?.let { m -> com.rfsentinel.app.ui.StatusPanel.Phase(
                        m.short, m.color, counts = m != com.rfsentinel.app.sdr.SdrRadio.Mode.SWEEP) } })
                },
                com.rfsentinel.app.sdr.RadioReference.status.takeIf { it.isNotBlank() && com.rfsentinel.app.util.Prefs.radioReferenceOn(this) }
                    ?.let { com.rfsentinel.app.ui.StatusPanel.Hardware(it) }
            )
            statusPanel.update(running, warning, hardware, if (locationOff) ::openLocationSettings else null,
                gpsInTitleBar(if (running && !locationOff) com.rfsentinel.app.ui.GpsDot.text(this, demoMode) else null))
            return
        }
        val locationOff = running && !locationOn() && !demoMode
        val hardware = listOf(
            com.rfsentinel.app.sdr.SdrRadio.status,
            com.rfsentinel.app.sdr.RadioReference.status.takeIf { com.rfsentinel.app.util.Prefs.radioReferenceOn(this) }.orEmpty()
        ).filter { it.isNotBlank() }
        when {
            locationOff -> binding.statusText.setOnClickListener { openLocationSettings() }
            // Two or more hardware lines fold into one: tap to see them all, tap again to fold.
            running && hardware.size > 1 -> binding.statusText.setOnClickListener { hardwareOpen = !hardwareOpen; updateStatus() }
            else -> { binding.statusText.setOnClickListener(null); binding.statusText.isClickable = false }
        }
        // This runs every second: what is already shown is not set again (each set lays out and redraws the screen).
        val minHeight = if (binding.statusText.hasOnClickListeners()) (48 * resources.displayMetrics.density).toInt() else 0
        if (binding.statusText.minHeight != minHeight) binding.statusText.minHeight = minHeight
        val line: CharSequence = when {
            !running -> "Idle. Tap Start to watch for cameras and speed limits"
            locationOff -> "⚠ $LOCATION_OFF"
            else -> "Watching for cameras and speed limits" +
                (com.rfsentinel.app.service.CellMonitor.lastAnomaly
                    ?.takeIf { System.currentTimeMillis() - it.first < 15 * 60_000L }
                    ?.let { " · ⚠ ${it.second.title}" } ?: "") +
                when {
                    hardware.isEmpty() -> ""
                    hardware.size == 1 || hardwareOpen -> hardware.joinToString("") { "\n$it" } + if (hardware.size > 1) "  ▴" else ""
                    // Folded: what is plugged in, by name ("RTL-SDR · HackRF").
                    else -> "\n" + hardware.joinToString(" · ") { it.substringBefore(" · ").substringBefore(": ") } + "  ▾"
                }
        }
        val gps = gpsInTitleBar(if (running && !locationOff) com.rfsentinel.app.ui.GpsDot.text(this, demoMode) else null)
        if (gps != null) binding.statusText.text = android.text.SpannableStringBuilder(gps).append(" · ").append(line)
        else com.rfsentinel.app.ui.VisualMode.text(binding.statusText, line)
    }

    /** The text style's hardware lines, unfolded (tap the status). */
    private var hardwareOpen = false

    /**
     * The GPS dot goes in the title bar, small, right of the app's name, so it takes no row of its own. A styled
     * header hides that title: then it's returned, for the status. In the side rail's small toolbar, only the GPS.
     */
    private fun gpsInTitleBar(@Suppress("UNUSED_PARAMETER") line: CharSequence?): CharSequence? {
        // ESMER-TRAFFIC2: neither the app's name nor the GPS status on the home screen - an empty title bar.
        supportActionBar?.apply { subtitle = null; title = "" }
        return null
    }


    /**
     * "Start" / "Stop" with its icon when both fit. Otherwise (large text, a narrow window) the word goes, never cut off, and the icon stays on its own: a play triangle to start, a stop square to stop (the colour and the
     * description say the same), centred in the button with no side padding so the icon is never clipped.
     */
    private var startIconPadding = -1
    private var startPadStart = 0
    private var startPadEnd = 0
    private var startMinWidth = 0
    private var startIconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_START

    /** ESMER-TRAFFIC2: Start / Stop sits small at the start of the title bar, where the app's name was. */
    private fun startButtonInTitleBar() {
        val bar = supportActionBar ?: return
        val b = binding.startStopButton
        val d = resources.displayMetrics.density
        (b.parent as? android.view.ViewGroup)?.removeView(b)
        val h = (36 * d).toInt()
        b.minHeight = h; b.minimumHeight = h
        b.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 14f)
        b.iconSize = (18 * d).toInt()
        b.iconPadding = (6 * d).toInt()
        b.setPaddingRelative((10 * d).toInt(), 0, (12 * d).toInt(), 0)
        startIconPadding = -1 // fitStartButton takes the new size as the button's own
        bar.setDisplayShowCustomEnabled(true)
        bar.setCustomView(b, androidx.appcompat.app.ActionBar.LayoutParams((104 * d).toInt(), h,
            android.view.Gravity.START or android.view.Gravity.CENTER_VERTICAL))
    }

    private fun fitStartButton() {
        val b = binding.startStopButton
        val d = resources.displayMetrics.density
        val running = shownRunning == true
        val label = if (running) "Stop" else "Start"
        val icon = if (running) R.drawable.ic_car_stop else R.drawable.ic_car_play
        if (startIconPadding < 0) { // the button as the layout made it
            startIconPadding = b.iconPadding; startPadStart = b.paddingStart; startPadEnd = b.paddingEnd; startMinWidth = b.minWidth
            startIconGravity = b.iconGravity
        }
        fun withWord() {
            b.text = label; b.setIconResource(icon); b.iconPadding = startIconPadding; b.iconGravity = startIconGravity
            b.setPaddingRelative(startPadStart, b.paddingTop, startPadEnd, b.paddingBottom); b.minWidth = startMinWidth
        }
        if (b.width == 0) { withWord(); return }
        val room = b.width - startPadStart - startPadEnd
        val drawn = b.transformationMethod?.getTransformation(label, b)?.toString() ?: label
        // The measured width runs a little short of what the button really needs (letter spacing, its own insets): a
        // word that only just fits by the measure showed cut off ("ST"), so it must fit with some room to spare.
        val textW = b.paint.measureText(drawn) * 1.1f + 6 * d
        val iconW = (b.iconSize.takeIf { it > 0 } ?: (24 * d).toInt()) + startIconPadding
        if (textW + iconW <= room) withWord()
        else {
            // The icon alone, in the middle of the button: "text start" gravity centres the icon with its text, here an
            // invisible zero-width one (with no text at all the button keeps the icon at its start).
            b.text = "​"; b.setIconResource(icon); b.iconPadding = 0
            b.iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
            b.setPaddingRelative(startPadStart, b.paddingTop, startPadEnd, b.paddingBottom); b.minWidth = (48 * d).toInt()
        }
    }

    /** Landscape or a short window (half of a split screen): Start / Stop is in a side rail. */
    private var railMode = false

    /**
     * [railMode]: Start/Stop goes in a narrow column on the left, and the title bar's icons go in a small
     * toolbar at the top, so the banner, status and map get nearly the whole height. Thinner margins too.
     * The activity is made again on a rotation or resize, so once is enough.
     */
    private fun sideRail() {
        val d = resources.displayMetrics.density
        val match = android.view.ViewGroup.LayoutParams.MATCH_PARENT
        val wrap = android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        val root = binding.root
        val rail = binding.controlRow
        root.setPaddingRelative((4 * d).toInt(), root.paddingTop, (4 * d).toInt(), (2 * d).toInt())
        // Everything moves to the right, in the same order.
        val column = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        (0 until root.childCount).map { root.getChildAt(it) }.forEach {
            root.removeView(it)
            if (it !== rail) column.addView(it)
        }
        // At the top of the right side: the toolbar (sound, settings, menu).
        val top = android.widget.LinearLayout(this).apply { gravity = android.view.Gravity.CENTER_VERTICAL }
        val bar = androidx.appcompat.widget.Toolbar(this).apply { setContentInsetsRelative(0, 0); contentInsetStartWithNavigation = 0 }
        top.addView(bar, android.widget.LinearLayout.LayoutParams(wrap, (28 * d).toInt()))
        column.addView(top, 0, android.widget.LinearLayout.LayoutParams(match, wrap))
        setSupportActionBar(bar)
        rail.orientation = android.widget.LinearLayout.VERTICAL
        val body = android.widget.LinearLayout(this)
        body.addView(rail, android.widget.LinearLayout.LayoutParams((44 * d).toInt(), match).apply { marginEnd = (4 * d).toInt() })
        body.addView(column, android.widget.LinearLayout.LayoutParams(0, match, 1f))
        root.addView(body, android.widget.LinearLayout.LayoutParams(match, 0, 1f))
        (binding.startStopButton.layoutParams as android.widget.LinearLayout.LayoutParams).apply {
            width = match; height = 0; weight = 1f; marginStart = 0; marginEnd = 0
        }
        binding.startStopButton.apply { minHeight = 0; minWidth = 0; minimumWidth = 0; setPaddingRelative(0, paddingTop, 0, paddingBottom) }
    }

    /** No GPS fix while Location is off: no camera or speed warnings. */
    private fun locationOn(): Boolean =
        (getSystemService(LOCATION_SERVICE) as? android.location.LocationManager)
            ?.let { androidx.core.location.LocationManagerCompat.isLocationEnabled(it) } != false

    private fun openLocationSettings() {
        try { startActivity(android.content.Intent(android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)) }
        catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(this, "Turn Location on in the phone's quick settings", android.widget.Toast.LENGTH_LONG).show()
        }
    }

    /** The TETRA bar, a few times a second while the screen is visible: only while a TETRA radio was heard in the last seconds. */
    private fun showTetraBar() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                while (true) {
                    val h = com.rfsentinel.app.sdr.TetraWatch.heard
                        ?.takeIf { ScanForegroundService.isRunning && System.currentTimeMillis() - it.at < com.rfsentinel.app.sdr.TetraWatch.HOLD_MS }
                    binding.tetraBar.visibility = if (h == null) View.GONE else View.VISIBLE
                    if (h != null) binding.tetraBar.set(com.rfsentinel.app.sdr.TetraWatch.level(h.snr), com.rfsentinel.app.sdr.RadioWatch.proximity(h.snr), h.trend)
                    delay(300L)
                }
            }
        }
    }

    /** The banner, status and speaker once a second while the screen is visible, and at once when Waze changes. */
    private fun observeAlerts() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                val stopWaze = com.rfsentinel.app.online.WazePolice.addListener {
                    runOnUiThread { if (lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)) tick() }
                }
                try {
                    while (true) {
                        tick()
                        delay(REFRESH_MS)
                    }
                } finally {
                    stopWaze()
                }
            }
        }
    }

    private fun tick() {
        updateBanner()
        updateStatus()
        refreshMuteButton()
    }

    private var bannerAlerts = emptySet<String>()

    /** A camera close by, a police aircraft or a Waze report; nothing when all is clear. */
    private fun updateBanner() {
        val banner = binding.threatBanner
        if (!ScanForegroundService.isRunning) {
            banner.visibility = View.GONE
            showBannerClose(false)
            return
        }
        banner.visibility = View.VISIBLE
        val threshold = Prefs.alertThreshold(this)
        val nearby = com.rfsentinel.app.online.AmbientThreats.top(this)
        val ambient = nearby?.takeIf { it.score > 0 }
        // The label without its changing distance.
        bannerAlerts = setOfNotNull(nearby?.label?.filterNot(Char::isDigit))
        closedAlerts = closedAlerts intersect bannerAlerts
        if (bannerAlerts.isNotEmpty() && closedAlerts.containsAll(bannerAlerts)) {
            banner.visibility = View.GONE
            showBannerClose(false)
            return
        }
        if (ambient != null) {
            showBanner("⚠ ${ambient.label}", com.rfsentinel.app.ui.ThemeManager.ink(this, when {
                ambient.score >= 85 -> 0xFFB3261E.toInt()
                ambient.score >= threshold -> 0xFFC8431A.toInt()
                else -> WEAK_COLOR
            }))
            showBannerClose(true)
            return
        }
        // Never an "All clear" bar.
        banner.visibility = View.GONE
        showBannerClose(false)
    }

    /** The banner's colour as last set; null: not yet. */
    private var bannerTint: Int? = null

    /** The banner's text and colour, each only when it changes: this runs every second, and setting them redraws the screen. */
    private fun showBanner(text: String, color: Int) {
        val banner = binding.threatBanner
        com.rfsentinel.app.ui.VisualMode.text(banner, text)
        if (bannerTint != color) { bannerTint = color; banner.background.mutate().setTint(color) }
    }

    /** The X on the banner, with room kept for it at the end of the text. Alerts still sound. */
    private fun showBannerClose(show: Boolean) {
        val close = binding.bannerClose
        if ((close.visibility == View.VISIBLE) == show) return
        close.visibility = if (show) View.VISIBLE else View.GONE
        close.setOnClickListener {
            closedAlerts = bannerAlerts
            binding.threatBanner.visibility = View.GONE
            showBannerClose(false)
        }
        val banner = binding.threatBanner
        val dp = resources.displayMetrics.density
        banner.setPaddingRelative(banner.paddingStart, banner.paddingTop, ((if (show) 44 else 12) * dp).toInt(), banner.paddingBottom)
    }

    /** Starts scanning if the app was set to on opening; asks only for the permissions scanning can't run without. */
    private fun maybeStartOnOpen() {
        if (!Prefs.autoStartOnOpen(this) || !Prefs.onboardingDone(this) || demoMode || ScanForegroundService.isRunning) return
        val missing = Permissions.required().filterNot { Permissions.granted(this, it) }
        if (missing.isEmpty()) startScanning() else permissionLauncher.launch(missing.toTypedArray())
    }

    private fun requestPermissionsAndStart() {
        val toAsk = (Permissions.required() + Permissions.optional())
            .filterNot { Permissions.granted(this, it) }
        if (toAsk.isEmpty()) startScanning() else permissionLauncher.launch(toAsk.toTypedArray())
    }

    private fun startScanning() {
        Prefs.setStartedByCar(this, false) // started by hand: leaving the car must not stop it
        try {
            ScanForegroundService.start(this)
        } catch (e: Exception) {
            android.util.Log.w("RFSentinel", "Scan didn't start", e)
            binding.statusText.text = "Couldn't start scanning. Check that Location is on, then tap Start again."
            return
        }
        binding.root.postDelayed({ updateStatus() }, 500)
    }

    private fun stopScanning() {
        Prefs.setStartedByCar(this, false) // a manual choice: leaving the car must not override it
        ScanForegroundService.stop(this)
        binding.root.postDelayed({ updateStatus() }, 300)
    }

    /** First launch: the setup wizard (theme, alerts, location, permissions). */
    private fun showOnboarding() {
        startActivity(Intent(this, com.rfsentinel.app.ui.SetupActivity::class.java))
    }

    override fun onPrepareOptionsMenu(menu: Menu): Boolean {
        val wazeOn = com.rfsentinel.app.ui.WazeUi.on(this)
        menu.findItem(R.id.action_waze_now)?.isVisible = wazeOn
        menu.findItem(R.id.action_waze_status)?.isVisible = wazeOn
        menu.findItem(R.id.action_fullscreen)?.isChecked = Prefs.fullscreen(this)
        val muted = Prefs.alertsMuted(this)
        val left = snoozeMinutesLeft()
        menu.findItem(R.id.action_mute)?.apply {
            setIcon(when { muted -> R.drawable.ic_car_volume_off; left > 0 -> R.drawable.ic_car_snooze; else -> R.drawable.ic_car_volume })
            title = when {
                muted -> "Alerts muted. Tap for sound"
                left > 0 -> "Alerts snoozed, $left min left. Tap for sound"
                else -> "Snooze alerts ${Prefs.snoozeMinutes(this@MainActivity)} min"
            }
        }
        // The icons are white vectors; tint them to the theme's action-bar ink so they stay
        // visible on Paper and red-only in Night Drive.
        val ink = com.google.android.material.color.MaterialColors.getColor(
            supportActionBar?.themedContext ?: this, androidx.appcompat.R.attr.colorControlNormal, android.graphics.Color.WHITE
        )
        for (i in 0 until menu.size()) menu.getItem(i).icon?.mutate()?.setTint(ink)
        // Snoozed: the minutes left on the speaker, like a radar detector's mute.
        menu.findItem(R.id.action_mute)?.let { item ->
            if (left > 0 && !muted) item.icon?.let { item.icon = MinutesBadge(it, left, ink) }
        }
        // Long-press: the other lengths, mute until turned back on, sound on. (After the toolbar has laid the button out.)
        binding.root.post { findViewById<View>(R.id.action_mute)?.setOnLongClickListener { muteMenu(it); true } }
        return super.onPrepareOptionsMenu(menu)
    }

    /** Whole minutes of snooze left, rounded up; 0 when not snoozed. */
    private fun snoozeMinutesLeft(now: Long = System.currentTimeMillis()): Long {
        val until = Prefs.alertsSnoozedUntil(this)
        return if (until > now) (until - now + 59_999) / 60_000 else 0
    }

    /** What the speaker shows (muted, minutes snoozed, sound on): the menu is redrawn when it changes, wherever it was changed from. */
    private var muteShown: Pair<Boolean, Long>? = null
    private fun refreshMuteButton() {
        val now = Prefs.alertsMuted(this) to snoozeMinutesLeft()
        if (now != muteShown) { muteShown = now; invalidateOptionsMenu() }
    }

    private fun soundOn() {
        Prefs.setAlertsMuted(this, false)
        Prefs.setAlertsSnoozedUntil(this, 0L)
        invalidateOptionsMenu()
        android.widget.Toast.makeText(this, "Alert sound on", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun snoozeFor(minutes: Int) {
        Prefs.setAlertsMuted(this, false)
        com.rfsentinel.app.receiver.AlertActionReceiver.snooze(this, minutes = minutes)
        invalidateOptionsMenu()
        android.widget.Toast.makeText(this, "Alerts snoozed for $minutes min · long-press for more", android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun muteMenu(anchor: View) {
        val silenced = Prefs.alertsSilenced(this)
        val popup = android.widget.PopupMenu(this, anchor)
        Prefs.SNOOZE_CHOICES.forEachIndexed { i, m -> popup.menu.add(0, i, i, "Snooze $m min") }
        popup.menu.add(0, MUTE_ITEM, 100, "Mute until I turn it back on")
        if (silenced) popup.menu.add(0, SOUND_ITEM, 101, "Sound on")
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                MUTE_ITEM -> {
                    Prefs.setAlertsMuted(this, true)
                    Prefs.setAlertsSnoozedUntil(this, 0L)
                    com.rfsentinel.app.util.Voice.silence()
                    invalidateOptionsMenu()
                    android.widget.Toast.makeText(this, "Alert sound and voice muted", android.widget.Toast.LENGTH_SHORT).show()
                }
                SOUND_ITEM -> soundOn()
                else -> snoozeFor(Prefs.SNOOZE_CHOICES[item.itemId])
            }
            true
        }
        popup.show()
    }

    /** The speaker icon with the snooze's minutes left in its corner. */
    private class MinutesBadge(private val icon: android.graphics.drawable.Drawable, minutes: Long, color: Int) : android.graphics.drawable.Drawable() {
        private val text = if (minutes > 99) "99+" else minutes.toString()
        private val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color; typeface = android.graphics.Typeface.DEFAULT_BOLD; textAlign = android.graphics.Paint.Align.RIGHT
        }
        override fun getIntrinsicWidth() = icon.intrinsicWidth
        override fun getIntrinsicHeight() = icon.intrinsicHeight
        override fun onBoundsChange(bounds: android.graphics.Rect) { icon.bounds = bounds }
        override fun draw(canvas: android.graphics.Canvas) {
            val b = bounds
            // The icon a little smaller, up and left, so the number fits bottom right without covering it.
            canvas.save()
            canvas.scale(0.78f, 0.78f, b.left.toFloat(), b.top.toFloat())
            icon.draw(canvas)
            canvas.restore()
            paint.textSize = b.height() * 0.48f
            canvas.drawText(text, b.right.toFloat(), b.bottom.toFloat() - b.height() * 0.02f, paint)
        }
        override fun setAlpha(alpha: Int) { icon.alpha = alpha; paint.alpha = alpha }
        override fun setColorFilter(cf: android.graphics.ColorFilter?) { icon.colorFilter = cf; paint.colorFilter = cf }
        @Deprecated("Deprecated in Java")
        override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        menuInflater.inflate(R.menu.menu_main, menu)
        return true
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            R.id.action_waze_now -> { com.rfsentinel.app.ui.WazeUi.checkNow(this); true }
            R.id.action_waze_status -> { com.rfsentinel.app.ui.WazeUi.openStatus(this); true }
            R.id.action_match_log -> { startActivity(Intent(this, DetectionLogActivity::class.java)); true }
            R.id.action_settings -> { startActivity(Intent(this, SettingsActivity::class.java)); true }
            R.id.action_fullscreen -> {
                Prefs.setFullscreen(this, !Prefs.fullscreen(this))
                (application as RFSentinelApp).applyFullscreen(this)
                true
            }
            R.id.action_export -> { Exporter.showExportMenu(this); true }
            R.id.action_traces -> { startActivity(Intent(this, com.rfsentinel.app.ui.TripsActivity::class.java)); true }
            R.id.action_history -> { startActivity(Intent(this, com.rfsentinel.app.ui.HistoryActivity::class.java)); true }
            // Like a radar detector's mute: a tap snoozes for the set length; muted or snoozed, a tap brings the sound back.
            R.id.action_mute -> {
                if (Prefs.alertsSilenced(this)) soundOn() else snoozeFor(Prefs.snoozeMinutes(this))
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }
}
