package com.rfsentinel.app.settings

import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.view.View
import android.widget.RadioButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.AdapterView
import android.widget.ArrayAdapter
import com.rfsentinel.app.ui.CustomThemes
import com.rfsentinel.app.ui.ThemeManager
import com.rfsentinel.app.ui.ThemeImport
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.core.widget.doAfterTextChanged
import androidx.appcompat.widget.AppCompatSpinner
import com.google.android.material.slider.Slider
import com.google.android.material.switchmaterial.SwitchMaterial
import com.rfsentinel.app.R
import com.rfsentinel.app.alpr.UpcomingAlerts.Close.Source as CloseSource
import com.rfsentinel.app.databinding.ActivitySettingsBinding
import com.rfsentinel.app.detect.Category
import com.rfsentinel.app.service.ScanForegroundService
import com.rfsentinel.app.usb.UsbPick
import com.rfsentinel.app.util.Prefs
import com.rfsentinel.app.util.applySystemBarInsets
import kotlinx.coroutines.launch

class SettingsActivity : AppCompatActivity() {

    companion object {
        /**
         * How well a setting's name matches the search: 3 it starts with it, 2 a word in it does, 1 it's inside a word,
         * 0 not at all (found by its ⓘ only).
         */
        internal fun matchScore(name: String, q: String): Int {
            val n = name.lowercase().trimStart { !it.isLetterOrDigit() }
            val i = n.indexOf(q)
            return when {
                i < 0 -> 0
                i == 0 -> 3
                Regex("""(^|[^\p{L}\p{N}])""" + Regex.escape(q)).containsMatchIn(n) -> 2
                else -> 1
            }
        }

        /** Opens Settings on one section (expanded and scrolled to): e.g. [SECTION_MAP] from the map. */
        const val EXTRA_SECTION = "open_section"
        const val SECTION_MAP = "map"
        const val SECTION_NAV = "navigation"
        const val SECTION_RADIO = "radio"
        /** Settings › Passed alerts log. */
        const val SECTION_PASS_LOG = "passlog"

        /** Settings opened on the RTL-SDR radio section, for screens that need a scan ticked there. */
        fun openRadio(from: android.content.Context) = from.startActivity(Intent(from, SettingsActivity::class.java).putExtra(EXTRA_SECTION, SECTION_RADIO))
        const val WAZE_WARNING_SHORT = "Use at your own risk. Reports come from third-party services ESMER TRAFFIC doesn't run or endorse " +
            "(OpenWeb Ninja with your own key, or Waze itself); your account, your responsibility."
        const val WAZE_WARNING = "Waze police reports are read through OpenWeb Ninja's Waze API with your own API key.\n\n" +
            "• Use this feature at your own risk.\n" +
            "• OpenWeb Ninja and Waze are third-party services. ESMER TRAFFIC isn't affiliated with them, doesn't endorse them, " +
            "and does not grant you any right to use them or their data: you're responsible for following their terms and your local laws.\n" +
            "• Each request sends a box of about 4 km around your position to OpenWeb Ninja, and may cost you money on your plan.\n" +
            "• Reports are unverified crowd reports and can be wrong or out of date.\n\n" +
            "It stays off unless you enable it, and you can turn it off at any time."

        const val WAZE_DIRECT_WARNING = "Direct reads Waze police reports from Waze itself, using the Waze app's own protocol.\n\n" +
            "• Use this feature at your own risk.\n" +
            "• ESMER TRAFFIC registers an anonymous Waze account on this phone (stored encrypted) and presents itself to Waze as the Waze app. " +
            "Each update sends Waze, a Google service, your IP address and your position rounded to a 1 km grid (about 500 m off at most), as often as you set below (every minute by default).\n" +
            "• Waze isn't affiliated with ESMER TRAFFIC and may change or block this at any time; you're responsible for following their terms and your local laws.\n" +
            "• Reports are unverified crowd reports and can be wrong or out of date. Only police reports are used.\n\n" +
            "It stays off unless you enable it, and you can switch back to OpenWeb Ninja or turn it off at any time."

        /**
         * Scroll position to restore after a theme change restyles this screen
         * (possibly twice: ours + AppCompat's night-mode switch).
         */
        private var resumeScroll: Int? = null
    }
    private lateinit var binding: ActivitySettingsBinding
    private var stopObservingPrefetch: (() -> Unit)? = null
    private var stopObservingDeflock: (() -> Unit)? = null
    private val categorySwitches = mutableMapOf<Category, SwitchMaterial>()
    /** What follows each category switch (its alert chips, its own controls): one listener calls them all. */
    private val switchFollowers = HashMap<SwitchMaterial, MutableList<(Boolean) -> Unit>>()

    private fun SwitchMaterial.onToggle(f: (Boolean) -> Unit) {
        val list = switchFollowers.getOrPut(this) {
            mutableListOf<(Boolean) -> Unit>().also { l -> setOnCheckedChangeListener { _, on -> l.toList().forEach { it(on) } } }
        }
        list += f
    }
    private var mappedCamerasSwitch: SwitchMaterial? = null
    /** What a switch last held. A default that follows another setting is written only once you move the switch. */
    private val switchWas = HashMap<SwitchMaterial, Boolean>()
    private fun moved(sw: SwitchMaterial) = switchWas.put(sw, sw.isChecked) != sw.isChecked
    private var wazeKeyInput: android.widget.EditText? = null
    private var aircraftStatusText: android.widget.TextView? = null
    private var wazeStatusText: android.widget.TextView? = null
    /** Settings › Passed alerts log, built in code: the screen's layout has no room left for another view id. */
    private lateinit var passLogHeader: TextView
    private lateinit var passLogBody: LinearLayout

    private fun SwitchMaterial.bindLive(on: Boolean, save: (Boolean) -> Unit) {
        isChecked = on
        setOnCheckedChangeListener { _, value -> save(value) }
    }

    private fun LinearLayout.toggle(text: String, on: Boolean, details: String? = null, save: (Boolean) -> Unit) =
        SwitchMaterial(this@SettingsActivity).apply {
            this.text = text
            bindLive(on, save)
        }.also { addView(if (details == null) it else infoRow(it, details)) }

    private fun LinearLayout.label(text: String, small: Boolean = false) = TextView(this@SettingsActivity).apply {
        this.text = text
        textSize = if (small) 12f else 14f
        if (small) alpha = 0.75f
        setPadding(0, if (small) 0 else dp(10), 0, dp(2))
    }.also { addView(it) }

    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    private fun spinner(labels: List<String>, selected: Int, description: String, save: (Int) -> Unit) =
        AppCompatSpinner(this).apply {
            adapter = ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_item, labels).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selected)
            contentDescription = description
            onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) = save(position)
                override fun onNothingSelected(parent: AdapterView<*>?) {}
            }
        }

    private fun slider(from: Int, to: Int, current: Int, step: Int = 1, description: String,
                       format: ((Int) -> String)? = null, save: (Int) -> Unit) = Slider(this).apply {
        valueFrom = from.toFloat()
        valueTo = to.toFloat()
        stepSize = step.toFloat()
        value = current.coerceIn(from, to).toFloat()
        contentDescription = description
        if (format != null) setLabelFormatter { format(it.toInt()) }
        addOnChangeListener { _, value, fromUser -> if (fromUser) save(value.toInt()) }
    }

    private val bannerPicker = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.GetContent()
    ) { uri ->
        if (uri == null) return@registerForActivityResult
        val ok = ThemeManager.setBanner(this, uri)
        Toast.makeText(
            this,
            if (ok) "Banner set - it shows on the main screen in themes with an animated header" else "That file isn't a readable image (max 8 MB)",
            Toast.LENGTH_LONG
        ).show()
        updateBannerButtons()
    }

    /** Transcribe saved voice: Android's speech recognizer needs the microphone permission, though the mic is never opened. */
    private val speechPermission = registerForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
    ) { granted ->
        setP25Transcribe(granted)
        if (!granted) { Toast.makeText(this, "Calls aren't transcribed without it", Toast.LENGTH_LONG).show(); transcribeBox?.isChecked = false }
    }
    private var transcribeBox: android.widget.CheckBox? = null

    /** Settings › Whisper model: download (with progress, cancel by tapping again) or delete. */
    private fun whisperButton(): View = com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
        val w = com.rfsentinel.app.sdr.P25Whisper
        var loading = false
        fun label() { text = if (w.ready(this@SettingsActivity)) "Delete Whisper model" else "Download Whisper model (75 MB)" }
        label()
        setOnClickListener {
            when {
                loading -> { w.cancel(); text = "Cancelling…" }
                w.ready(this@SettingsActivity) -> MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle("Delete the Whisper model?")
                    .setMessage("Calls are transcribed by Android's recognizer again (Android 13 and newer). You can download it again later.")
                    .setPositiveButton("Delete") { _, _ -> w.delete(this@SettingsActivity); label() }
                    .setNegativeButton("Cancel", null)
                    .show()
                else -> {
                    loading = true; text = "Downloading… 0%"
                    w.download(this@SettingsActivity, { pct -> post { if (loading) text = "Downloading… $pct% · tap to cancel" } }) { err ->
                        post {
                            loading = false; label()
                            if (err != null && err != "cancelled") Toast.makeText(this@SettingsActivity, "Whisper model not downloaded: $err", Toast.LENGTH_LONG).show()
                        }
                    }
                }
            }
        }
    }

    private fun setP25Transcribe(on: Boolean) {
        Prefs.setP25Transcribe(this, on); com.rfsentinel.app.sdr.P25Transcribe.enabled = on
    }

    /** Known cameras silenced from the map (tap a camera > Ignore alerts). */
    private fun updateIgnoredCamerasText() {
        val n = com.rfsentinel.app.alpr.IgnoredCameras.count(this)
        binding.ignoredCamerasText.text = "$n camera${if (n == 1) "" else "s"} with alerts turned off · faded on the map"
        binding.ignoredCamerasText.shownIf(n > 0)
        binding.ignoredCamerasButton.shownIf(n > 0)
    }

    /** Speed, voice and a test button for spoken alerts; changes apply right away. */
    private fun setupVoiceControls() {
        val voice = com.rfsentinel.app.util.Voice
        val rates = mapOf(R.id.voiceRateSlow to 0.8f, R.id.voiceRateNormal to 1.0f, R.id.voiceRateFast to 1.25f)
        val current = Prefs.voiceRate(this)
        binding.voiceRateGroup.check(rates.minByOrNull { kotlin.math.abs(it.value - current) }!!.key)
        binding.voiceRateGroup.setOnCheckedChangeListener { _, id -> rates[id]?.let { Prefs.setVoiceRate(this, it) } }
        setupVoicePitch()
        // Louder than the phone's volume alone allows: music in the car often drowns the voice.
        fun boostLabel(db: Int) = "Voice loudness: " + if (db == 0) "normal" else "+$db dB"
        binding.voiceBoostSlider.value = Prefs.voiceBoostDb(this).toFloat()
        binding.voiceBoostLabel.text = boostLabel(Prefs.voiceBoostDb(this))
        binding.voiceBoostSlider.setLabelFormatter { if (it == 0f) "normal" else "+${it.toInt()} dB" }
        binding.voiceBoostSlider.addOnChangeListener { _, v, fromUser ->
            binding.voiceBoostLabel.text = boostLabel(v.toInt())
            if (fromUser) Prefs.setVoiceBoostDb(this, v.toInt())
        }
        binding.voiceBoostSlider.addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(slider: com.google.android.material.slider.Slider) {}
            override fun onStopTrackingTouch(slider: com.google.android.material.slider.Slider) {
                com.rfsentinel.app.util.AlertPlayer.testVoice(this@SettingsActivity, binding.shortVoiceSwitch.isChecked)
            }
        })
        binding.voicePauseMusicSwitch.bindLive(Prefs.voicePausesMusic(this)) { Prefs.setVoicePausesMusic(this, it) }
        // Tests what is on screen (Settings save when you leave), so the short switch counts right away.
        binding.voiceTestButton.setOnClickListener {
            com.rfsentinel.app.util.AlertPlayer.testVoice(this, binding.shortVoiceSwitch.isChecked)
        }

        fun label(v: android.speech.tts.Voice, i: Int) =
            "${v.locale.getDisplayCountry(java.util.Locale.ENGLISH).ifEmpty { "English" }} · voice ${i + 1}" +
                (if (v.isNetworkConnectionRequired) " · online" else "") +
                (if (v.quality >= android.speech.tts.Voice.QUALITY_HIGH) " · high quality" else "")
        fun showVoice() {
            val list = voice.voices
            val chosen = Prefs.voiceName(this)?.let { n -> list.indexOfFirst { it.name == n } }?.takeIf { it >= 0 }
            binding.voiceText.text = when {
                list.isEmpty() -> "Uses the phone's speech engine (Google's when installed), in English."
                chosen != null -> "Voice: ${label(list[chosen], chosen)}"
                else -> "Voice: automatic (${label(list[0], 0)})"
            }
        }
        voice.warmUp(this) { runOnUiThread { if (!isDestroyed) showVoice() } }
        showVoice()
        binding.voicePickButton.setOnClickListener {
            val list = voice.voices
            if (list.isEmpty()) {
                Toast.makeText(this, "The speech engine is still starting - try again in a moment", Toast.LENGTH_SHORT).show()
                voice.warmUp(this); return@setOnClickListener
            }
            val names = listOf("Automatic (best English voice)") + list.mapIndexed { i, v -> label(v, i) }
            val sel = Prefs.voiceName(this)?.let { n -> list.indexOfFirst { it.name == n } + 1 } ?: 0
            MaterialAlertDialogBuilder(this)
                .setTitle("Voice for spoken alerts")
                .setSingleChoiceItems(names.toTypedArray(), sel) { _, which ->
                    // Each pick is spoken right away so you can compare.
                    Prefs.setVoiceName(this, if (which == 0) null else list[which - 1].name)
                    voice.voiceChanged(this)
                    com.rfsentinel.app.util.AlertPlayer.testVoice(this, binding.shortVoiceSwitch.isChecked)
                    showVoice()
                }
                .setPositiveButton("Done", null)
                .setNeutralButton("Speech engine settings") { _, _ ->
                    runCatching { startActivity(android.content.Intent("com.android.settings.TTS_SETTINGS")) }
                }
                .show()
        }
    }

    /** [log]'s export, with the USB devices plugged in. */
    private fun hwReport(log: com.rfsentinel.app.util.HwLog): String = com.rfsentinel.app.util.HwLogs.report(this, log)

    /** RTL-SDR radio › Export the RTL-SDR log: one file to send to the developer. */
    private fun exportSdrLog() = shareLog("sdr", "ESMER TRAFFIC RTL-SDR log") { hwReport(com.rfsentinel.app.util.HwLogs.sdr) }

    /** Writes [text] to a .txt file and offers to send it (email, messages, Drive...): for testers without adb. */
    private fun shareLog(name: String, subject: String, text: () -> String) {
        lifecycleScope.launch {
            val uri = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val file = java.io.File(com.rfsentinel.app.util.Exporter.exportsDir(this@SettingsActivity), "rfsentinel-$name-log-${com.rfsentinel.app.util.Exporter.stamp()}.txt")
                    file.writeText(text())
                    androidx.core.content.FileProvider.getUriForFile(this@SettingsActivity, "$packageName.fileprovider", file)
                }.getOrNull()
            }
            if (uri == null) { Toast.makeText(this@SettingsActivity, "Couldn't create the log file", Toast.LENGTH_SHORT).show(); return@launch }
            startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_STREAM, uri)
                .putExtra(Intent.EXTRA_SUBJECT, subject)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Export log"))
        }
    }

    /** RTL-SDR radio › Record P25 voice calls: the kept .wav files, to send. */
    private fun shareRawSdr() {
        val files = com.rfsentinel.app.sdr.P25Record.rawFiles(this)
        if (files.isEmpty()) { Toast.makeText(this, "Nothing captured yet: turn on Log everything the RTL-SDR hears", Toast.LENGTH_LONG).show(); return }
        com.rfsentinel.app.util.Exporter.shareFiles(this, files, "audio/wav", "ESMER TRAFFIC raw SDR captures (${files.size})", "Share raw SDR captures")
    }

    private fun shareP25Recordings() {
        val files = com.rfsentinel.app.sdr.P25Record.files(this)
        if (files.isEmpty()) { Toast.makeText(this, "No P25 calls recorded yet", Toast.LENGTH_SHORT).show(); return }
        com.rfsentinel.app.util.Exporter.shareFiles(this, files, "audio/wav", "ESMER TRAFFIC P25 recordings (${files.size})", "Share P25 recordings")
    }

    /** RTL-SDR radio: the drop-down picking which radio the SDR driver uses ([com.rfsentinel.app.usb.UsbPick]). */
    private val usbPickRows = ArrayList<View>()

    /** Rebuilt on every return to Settings, so they list what's plugged in now. */
    private fun updateUsbPickers() {
        usbPickRows.forEach { (it.parent as? android.view.ViewGroup)?.removeView(it) }
        usbPickRows.clear()
        val all = runCatching { getSystemService(android.hardware.usb.UsbManager::class.java)?.deviceList?.values?.toList() }
            .getOrNull().orEmpty()
        fun add(kind: UsbPick.Kind, under: View, label: String, about: String) {
            val saved = Prefs.usbPick(this, kind.key)
            val ids = mutableListOf<String?>(null)
            val names = mutableListOf("Auto")
            UsbPick.candidates(kind, all).distinctBy { UsbPick.id(it) }.forEach { ids += UsbPick.id(it); names += UsbPick.label(it) }
            if (saved != null && saved !in ids) { ids += saved; names += "${Prefs.usbPickName(this, kind.key) ?: saved} · unplugged" }
            val row = choiceRow(label, names, ids.indexOf(saved)) { i ->
                if (ids[i] == Prefs.usbPick(this, kind.key)) return@choiceRow
                Prefs.setUsbPick(this, kind.key, ids[i], names[i].removeSuffix(" · unplugged"))
            }
            val parent = under.parent as android.view.ViewGroup
            val at = parent.indexOfChild(under) + 1
            parent.addView(row, at)
            info(row, "$about Only one runs at a time. Two of the same model can't be told apart: the first one found is used.", label)
            usbPickRows += parent.getChildAt(at)
        }
        add(UsbPick.Kind.SDR, binding.sdrStatusText, "SDR", "Which RTL-SDR or HackRF to use when more than one is plugged in. " +
            "Auto takes the first one found. A new pick starts the next time scanning starts.")
    }

    private fun updateSdrStatus() {
        binding.sdrStatusText.text = com.rfsentinel.app.sdr.SdrRadio.status.ifBlank { "RTL-SDR / HackRF: not connected" }
    }

    /** A foldable settings section: its header, its content and what the ⓘ button explains. */
    private class Section(val key: String, val header: android.widget.TextView, val body: View, val info: String)

    /** A folded section on screen, for the search: its header row, divider, body and fold state. */
    private class SectionUi(
        val title: String, val info: String, val row: View, val divider: View?, val body: View,
        val restore: () -> Unit, val expand: () -> Unit, val setOpen: (Boolean) -> Unit
    )

    private val sectionUi = mutableListOf<SectionUi>()
    /** RTL-SDR radio's folding groups: each one opens while searching (true) and goes back to its fold (false). */
    private val radioFolds = mutableListOf<(Boolean) -> Unit>()

    private val sectionIcons = mapOf(
        "general" to R.drawable.ic_settings, "appearance" to R.drawable.ic_set_palette, "detect" to R.drawable.ic_set_visibility,
        "autostart" to R.drawable.ic_set_power,
        "cameras" to R.drawable.ic_set_camera, "cell" to R.drawable.ic_car_tower, "alerts" to R.drawable.ic_set_bell,
        "voice" to R.drawable.ic_car_voice, "overlay" to R.drawable.ic_set_overlay, "map" to R.drawable.ic_map,
        "navigation" to R.drawable.ic_nav_navigation,
        "radio" to R.drawable.ic_set_antenna,
        "passlog" to R.drawable.ic_view_list,
        "data" to R.drawable.ic_set_storage, "more" to R.drawable.ic_set_info
    )

    private fun sections() = listOf(
        Section("general", binding.headerGeneral, binding.sectionGeneral,
            "Setup wizard: walks through the permissions and main choices again.\n\n" +
                "Update check: asks GitHub at most every 6 hours and only speaks up when a new version is out.\n\n" +
                "Check for updates: asks GitHub for a newer version now. \"Install now\" downloads it and installs it over this " +
                "one (Android asks you once to allow ESMER TRAFFIC to install apps, then shows its own Update card). Settings and " +
                "saved data are kept, and scanning stops while it installs.\n\n" +
                "Discreet mode: hides details on the lock screen and in notifications.\n\n" +
                "Fullscreen: hides the status bar and Android's navigation bar for more room.\n\n" +
                "Screen: \"On while charging\" suits a car or a desk; \"Normal\" turns off like other apps.\n\n" +
                "Screen rotation: phones like the Pixel never auto-rotate upside down. \"Auto-rotate, upside down too\" turns " +
                "the app whichever way the phone is held, upside down included (rotation lock still applies); \"Always upside down\" " +
                "keeps the USB-C port at the top (an antenna or a USB radio plugged in). The status bar and " +
                "Android's own navigation buttons or gestures turn with it and work normally. Only while the app is on screen: " +
                "other apps and the home screen stay as usual."),
        Section("appearance", binding.headerAppearance, binding.sectionAppearance,
            "Banner image: shown above the animated header in the styled themes (Night Drive, Synthwave...); " +
                "in DedSec and fsociety it replaces the poster. The image is copied privately into the app."),
        Section("detect", binding.headerDetect, binding.sectionDetect,
            "Each kind of alert can be turned on or off.\n\n" +
                "GPS / satellite checks cover every system the phone hears: GPS, GLONASS, Galileo, BeiDou, QZSS and NavIC.\n\n" +
                (if (Prefs.SDR) "Two-way radio needs an RTL-SDR dongle or a HackRF on USB.\n\n" else "") +
                (if (Prefs.AIRCRAFT) "Police aircraft and Waze reports are online sources, off by default. Aircraft: every minute, a position " +
                "rounded to about 1 km goes to the community ADS-B feeds adsb.fi / adsb.lol; matched against a list of " +
                "about 1,400 US and Canadian law-enforcement aircraft, plus unlisted aircraft circling low overhead. Only a strong match " +
                "within the alert distance alerts; the rest are listed and logged. With an RTL-SDR " +
                "set up as an ADS-B receiver, aircraft are also heard directly, and the online feeds can be turned off. "
                else "Waze reports are an online source, off by default. ") +
                "Waze: crowd reports (police, and any other kind you tick), at your own risk. Either through your own OpenWeb Ninja key " +
                "(Waze never sees you), or Waze direct: no key, free, but an anonymous Waze account on this phone sends Waze (Google) your " +
                "IP address and a position rounded to a 1 km grid.\n" +
                "• Alert range: how close a report must be to alert. Map range: how far the map shows them.\n" +
                "• Check every: how often Waze is asked. Slower when parked, faster on fast roads (direct), if you leave that on. " +
                "OpenWeb Ninja bills every check.\n" +
                "• Only alert for reports ahead: while you drive, only reports on your road ahead of you alert (checked against " +
                "the map's roads, from OpenFreeMap); the others stay on the list but stay quiet.\n" +
                "• Call out again: speaks at 1 km, 500 m and 200 m as a report gets closer (voice alerts on, or in the car).\n" +
                "• Each kind of report has its own level: sound and voice, notification only, or silent (list and map only).\n" +
                "• Menu › Check Waze now checks right now. Waze status shows what is sent, and when."),
        Section("autostart", binding.headerAutoStart, binding.sectionAutoStart,
            "When the phone starts: begins scanning after a reboot.\n\n" +
                "When the app opens: begins scanning each time you open the app, so camera and other alerts are on " +
                "without tapping Start. Stopping it by hand keeps it stopped until the app is opened again.\n\n" +
                "In the car: starts scanning when ESMER TRAFFIC opens on the Android Auto screen and stops when you leave."),
        Section("cameras", binding.headerCameras, binding.sectionCameras,
            "Plate-reader and speed / red-light camera positions come from OpenStreetMap.\n\n" +
                "Download automatically: fetches the cameras of the map area you look at (the Overpass server sees that area, like map tiles).\n\n" +
                "Download around me: saves the cameras within the radius for offline use. Larger areas take longer and use more data.\n\n" +
                "US & Canada: every plate reader in DeFlock's hourly OpenStreetMap snapshot " +
                "(cdn.deflock.me sees only the download, not your position); refreshes weekly on Wi-Fi.\n\n" +
                "To silence one camera: tap it on the map > Ignore alerts.\n\n" +
                "CCTV cameras: ordinary surveillance cameras volunteers mapped in OpenStreetMap (street, shop, building cameras). " +
                "Everything within the download radius around you is fetched in the background; they show from city zoom, with a " +
                "shaded area where their direction is mapped when you zoom in close. Most are wired, so the scan can't detect them. " +
                "Public ones by default; private outdoor and indoor ones on request. Map only, no alerts.\n\n" +
                "Delete downloaded cameras: removes the saved plate, speed, red-light and CCTV cameras (they download again as you use the map).\n\n" +
                "Warn when over the speed limit: says \"Speed limit 60\" when you've been more than the set margin over the posted limit " +
                "for 4 seconds, then at most once a minute while you stay over (at once if the limit drops, e.g. into a school zone). " +
                "Don't warn below: no over-speed warning while you're driving slower than this (Off = always warn). " +
                "In NSW the limits are Transport for NSW's speed zones and school zones (with their hours and term dates), built into the app " +
                "and working offline (CC BY 4.0). Elsewhere it uses the route's limits while navigating, or the route server's when " +
                "Map > speed limit without a destination is on. Needs scanning to be running."),
        Section("cell", binding.headerCell, binding.sectionCell,
            "Tower change alerts are frequent while driving; most useful when parked.\n\n" +
                "Turning off \"Allow 2G\" (Android 12+) is the strongest protection against fake towers: " +
                "2G has no network authentication, which is what IMSI catchers exploit.\n\n" +
                "Android 15+ (e.g. Pixel 8+) can itself warn you when a network asks for your SIM's identity or turns " +
                "encryption off: Security & privacy > More security & privacy > Cellular security > Network notifications."),
        Section("alerts", binding.headerAlerts, binding.sectionAlerts,
            "Threshold: \"Weak\" alerts on every match (more false alarms); \"Strong only\" on near-certain ones.\n\n" +
                "Vibration: 1 pulse weak, 2 probable, 3 strong.\n\n" +
                "Radar-detector sound (off by default): radar-detector alert sounds instead of the plain beeps - " +
                "by strength (effect 1 strong, 2 probable, 3 weak, 4 following) or always the effect you pick - then " +
                "the short voice says what it is (\"Speed camera\"). " +
                "\"GPS connected\" when the GPS locks (can be turned off); optional start beep (power-on sweep) when a scan starts, off by default."),
        Section("voice", binding.headerVoice, binding.sectionVoice,
            "Speaks each alert, for example while driving. Short alerts say just the type " +
                "(\"Police\", \"Speed camera, 50\").\n\n" +
                "Voice loudness: makes the voice louder than the volume alone allows (up to +15 dB, without distorting), " +
                "for when music drowns it out - in the car too. Release the slider to hear it.\n\n" +
                "Pause music while an alert is spoken: music stops for the alert and carries on after it, " +
                "instead of only getting quieter."),
        Section("overlay", binding.headerOverlay, binding.sectionOverlay,
            "Shown over other apps (Waze, Maps...) while scanning. Needs Android's \"Display over other apps\" permission.\n\n" +
                "Bubble: each new alert shows what was detected in a small card beside it for a few seconds.\n\n" +
                "Mini map: the map around you, with the cameras and Waze reports of the app's map. Drag to move, pinch to zoom, " +
                "corner handle to resize, tap to open the full map."),
        Section("map", binding.headerMap, binding.sectionMap,
            "What the map shows.\n\n" +
                "Plate, speed and red-light cameras: from OpenStreetMap (Known cameras has the downloads, warnings and CCTV).\n\n" +
                "Cell towers: placed where your phone heard each one strongest - an estimate, not the tower's real position.\n\n" +
                "The map button turns the map: north up, then with your direction of travel, then the 3D driving view - like " +
                "a car navigation app, your arrow low on the screen, closer in town and further ahead at speed.\n\n" +
                "3D view angle: how far the driving view leans back; 0° is straight down. On fast roads it leans up to 10° further, to 60° at most on OpenFreeMap and 85° on Mapbox.\n\n" +
                "Speedometer: your speed (from the GPS) in the bottom left corner of the live map, and next to it the posted speed " +
                "limit as a road sign: a red ring, or a \"SPEED LIMIT\" plate where distances are in miles. Your speed turns red " +
                "above the limit. While you are guided the limits along the route come with it (one more question to the route server " +
                "for the stretch ahead, nothing about where else you go). Not navigating, the limit needs the extra switch: it asks the route " +
                "server which road you are on about every 12 seconds while you drive, so that server learns where you drive - it " +
                "is off until you turn it on. Limits are OpenStreetMap's: where none is mapped there is no sign.\n\n" +
                "The full screen map has a button that hides the toolbar, the system bars and the bottom bar (the speedometer, " +
                "alert cards and, while guiding, the turn banner stay).\n\n" +
                "Position marker: your position on the map as an arrow or a car seen from above - sedan, hatchback, wagon, SUV, pickup, " +
                "sports car, racer, convertible, mini, van, truck, taxi or motorcycle - in 16 colours, from small to very large. " +
                "It turns with your direction of travel.\n\n" +
                "Recenter: while you drive, the map goes back to following you ten seconds after you last touched it (like Google Maps); " +
                "parked it stays where you put it. The speedometer's card turns red while you are over the posted limit.\n\n" +
                "Default zoom: how close the map follows you. The 3D driving view pulls back from it as you speed up; the " +
                "north-up and heading-up views sit half a level wider. 17 is close to Waze.\n\n" +
                "Map provider: OpenFreeMap (OpenStreetMap data, free, no account) or Mapbox (Mapbox's own map: 3D buildings, " +
                "day and night light). Mapbox loads its map from Mapbox's servers, which see the area you look at, like any " +
                "online map; its usage statistics are switched off. The floating mini map always uses OpenFreeMap."),
        Section("navigation", binding.headerNav, binding.sectionNav,
            "Turn-by-turn directions: the search button on the map finds a place (or long-press the map), shows up to three " +
                "routes with the time each takes, and guides you with a banner, lane arrows and spoken directions.\n\n" +
                "Spoken directions play through the navigation voice (music dips under them, as in Maps) and follow the voice " +
                "speed and loudness chosen under Alerts. They are separate from the alert mute and snooze.\n\n" +
                "Network use: routes come from Valhalla on the OpenStreetMap Germany server and places from Photon (komoot), and OpenStreetMap's Nominatim too for a search you submit. They " +
                "see what you search for, where you start, stop and finish, and your IP address - never what you scan. Nothing is " +
                "asked until you search, long-press the map or start a route; search sends your position rounded to about 1 km.\n\n" +
                "Looking for petrol, charging, food and the like asks OpenStreetMap's Overpass servers (as the camera downloads do): " +
                "your position rounded to about 1 km, or the road ahead as points rounded to about 200 m.\n\n" +
                "Avoiding speed cameras and plate readers: the route server is asked for the route again with the road of each " +
                "camera on it left out (a few times), so it also sees those places on your route - nothing else about the cameras " +
                "or what you scan.\n\n" +
                "Not included: live traffic (the arrival time starts from the route's usual driving time and then follows how you really " +
                "drive), speed limits and offline routes.\n\n" +
                "Home, Work, starred and recent places are kept on this phone only."),
        Section("radio", binding.headerRadio, binding.sectionRadio,
            "An RTL-SDR dongle or a HackRF on USB notices two-way radios transmitting nearby, from signal strength only - nothing is " +
                "decoded or recorded. Needs Two-way radio on (What to detect).\n\n" +
                "Sensitivity: how far above the noise a burst must be to count. Lower hears farther radios, and more false alarms.\n\n" +
                "Bands: the built-in North American public-safety bands, your own bands (one per line, \"380-400 TETRA\"), " +
                "ranges never to report (\"462-469 business band\"), and frequencies to watch (\"154.4300 County fire\"), " +
                "which are reported whenever they're active.\n\n" +
                "Hits show in the main list (Radio filter). Closer / moving away: called out when the signal changes by the set " +
                "amount - a rough guide only.\n\n" +
                "Cellular transmitters (LTE uplink, off by default): also watches the phone / modem side of the in-range LTE " +
                "bands (600 / 700 / 850 / 1700 MHz, including Band 14, the US public-safety broadband band FirstNet uses) for a transmitter close to you. Energy only, nothing decoded or identified. " +
                "Few things drive around with a mobile router always transmitting, so a cellular signal that travels with you " +
                "is a useful sign; a phone alone is not. It adds time to " +
                "each sweep while it's on.\n\n" +
                "Frequency names: import a CSV (RadioReference's export, CHIRP, or any file with a frequency and a name column), " +
                "then Watch this list to report its channels whenever they're active, " +
                "or let RadioReference name the FCC licences near you (US): needs your own RadioReference Premium login and a " +
                "RadioReference developer key; your position rounded to ~1 km is sent to RadioReference, at most once a day per area.\n\n" +
                "Changes apply from the next sweep while scanning.\n\n" +
                "Not working? Export the RTL-SDR log and send it to the developer."),
        Section("passlog", passLogHeader, passLogBody,
            "Saves one record each time you drive past a speed camera, a red-light camera, a Waze police report or a Waze " +
                "mobile speed camera you were warned about: when, what it was, the limit, your GPS speed, how far over or under " +
                "the limit you were, where it is, and the road when it is known. Off by default.\n\n" +
                "The record is made where you came closest to it, not when the alert sounded. Spots you were warned about but " +
                "never drove past are not saved, and staying near one saves it only once. Traffic cameras that don't fine are " +
                "not logged.\n\n" +
                "The limit is the camera's own when it is known, otherwise the road's limit (marked \"held\" when the last known " +
                "limit was kept for a stretch with none).\n\n" +
                "Menu › Passed alerts log lists the records, newest first; tap one to see it on the map. Kept on this phone " +
                "only, never sent anywhere. Records older than Keep records for are deleted automatically."),
        Section("data", binding.headerData, binding.sectionData,
            "Everything stays on this phone.\n\n" +
                "Changes on this screen are saved automatically."),
        Section("more", binding.headerMore, binding.sectionMore,
            "About & sources: version, licence, where the data comes from, and the app's limits.\n\n" +
                "Crash log: if ESMER TRAFFIC ever closes unexpectedly, what went wrong is saved on this phone (never sent " +
                "automatically). Export it to send to the developer; the app also offers this the next time it opens.")
    )

    /** Folds each section under a tappable header (remembered) with an ⓘ button for the details. */
    private fun setupSections() {
        val ui = getSharedPreferences("settings_sections", MODE_PRIVATE)
        val defaultOpen = setOf("general", "detect", "alerts")
        val dp = resources.displayMetrics.density
        val ripple = android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        val divider = androidx.core.graphics.ColorUtils.setAlphaComponent(
            com.google.android.material.color.MaterialColors.getColor(binding.root, com.google.android.material.R.attr.colorOnSurface), 0x22)
        if (!Prefs.CELL_NETWORK) { binding.headerCell.visibility = View.GONE; binding.sectionCell.visibility = View.GONE }
        if (!Prefs.SDR) { binding.headerRadio.visibility = View.GONE; binding.sectionRadio.visibility = View.GONE }
        sections().filter { (Prefs.CELL_NETWORK || it.key != "cell") && (Prefs.SDR || it.key != "radio") }.forEachIndexed { i, s ->
            val parent = s.header.parent as android.widget.LinearLayout
            val at = parent.indexOfChild(s.header)
            parent.removeView(s.header)
            val title = s.header.text.toString()
            s.header.layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            s.header.setPadding(0, (14 * dp).toInt(), 0, (14 * dp).toInt())
            val info = android.widget.TextView(this).apply {
                text = "ⓘ"
                textSize = 20f
                setTextColor(s.header.currentTextColor)
                minWidth = (48 * dp).toInt(); minHeight = (48 * dp).toInt(); gravity = android.view.Gravity.CENTER
                setBackgroundResource(ripple)
                contentDescription = "About $title"
                setOnClickListener {
                    MaterialAlertDialogBuilder(this@SettingsActivity).setTitle(title).setMessage(s.info)
                        .setPositiveButton("OK", null).show()
                }
            }
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setBackgroundResource(ripple)
                addView(android.widget.ImageView(this@SettingsActivity).apply {
                    setImageResource(sectionIcons.getValue(s.key))
                    imageTintList = android.content.res.ColorStateList.valueOf(s.header.currentTextColor)
                    importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }, android.widget.LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply { marginEnd = (10 * dp).toInt() })
                addView(s.header)
                addView(info)
            }
            parent.addView(row, at, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
            val dividerView = if (i == 0) null else View(this).apply { setBackgroundColor(divider) }
            dividerView?.let { parent.addView(it, at,
                android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, maxOf(1, dp.toInt()))) }
            s.body.setPadding(0, 0, 0, (10 * dp).toInt())
            val requested = intent.getStringExtra(EXTRA_SECTION) == s.key
            if (requested) ui.edit().putBoolean(s.key, true).apply()
            var open = ui.getBoolean(s.key, s.key in defaultOpen)
            fun show() {
                s.body.visibility = if (open) View.VISIBLE else View.GONE
                s.header.text = (if (open) "▾  " else "▸  ") + title
                row.contentDescription = "$title, ${if (open) "expanded" else "collapsed"}"
            }
            show()
            // After the sections above have laid out (expanded / collapsed), so the header lands on top.
            if (requested) binding.root.postDelayed({ if (!isFinishing) binding.root.smoothScrollTo(0, row.top) }, 250)
            row.setOnClickListener {
                open = !open
                ui.edit().putBoolean(s.key, open).apply()
                show()
            }
            sectionUi += SectionUi(title, s.info, row, dividerView, s.body, restore = { show() }, expand = {
                s.body.visibility = View.VISIBLE
                s.header.text = "▾  $title"
            }, setOpen = { want ->
                open = want
                ui.edit().putBoolean(s.key, open).apply()
                show()
            })
        }
    }

    // ---- ⓘ details beside a setting -----------------------------------------------------------

    /** What an ⓘ says (its tag), so the search finds a setting by its details too. */
    private class InfoText(val text: String)

    /** The ⓘ: tapping it shows [text] under [title] (the setting's own label when not given). */
    private fun infoIcon(text: String, title: () -> String): View =
        com.rfsentinel.app.ui.infoIcon(this, text, title).apply { tag = InfoText(text) }

    private fun labelOf(view: View) = ((view as? android.widget.TextView)?.text ?: "").toString().removePrefix("▾  ").substringBefore(":").trim()

    /** [view] with its ⓘ at the end of the row (for a view not yet added anywhere). */
    private fun infoRow(view: View, text: String, title: String? = null): View {
        val wrap = (view.layoutParams?.width ?: android.view.ViewGroup.LayoutParams.MATCH_PARENT) == android.view.ViewGroup.LayoutParams.WRAP_CONTENT
        return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(view, if (wrap) android.widget.LinearLayout.LayoutParams(-2, -2)
                else android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(infoIcon(text) { title ?: labelOf(view) })
            // A hidden setting takes its ⓘ with it.
            if (view.visibility == View.GONE) visibility = View.GONE
        }
    }

    /**
     * A What to detect row: the label with its ⓘ ([info]) right after the text, then the switch and its ▾ ([fold]).
     * A row with no ▾ keeps the slot empty, so every switch in the list lines up.
     */
    /** Under plate cameras: alerts for the plate cameras mapped in OpenStreetMap. */
    private fun addCameraControls() {
        mappedCamerasSwitch = SwitchMaterial(this).apply {
            text = "Mapped cameras"
            isChecked = Prefs.mappedCameras(this@SettingsActivity)
            switchWas[this] = isChecked
        }
        binding.categoryContainer.addView(detectRow(mappedCamerasSwitch!!,
            "Alerts for plate cameras mapped in OpenStreetMap. Speed and red-light cameras have their own switch under Known cameras."))
    }

    /**
     * Settings > Known cameras > Warn when over the speed limit, and by how much. Built here rather than in the layout:
     * the settings layout is at the limit of views its generated binding can hold.
     */
    /** Settings > Alerts: the alert sound, classic or a calmer one; each choice plays as you pick it. Built in code (binding limit). */
    private fun setupAlertSoundStyle() {
        val box = binding.soundSwitch.parent as android.view.ViewGroup
        val names = com.rfsentinel.app.util.Beeper.STYLE_NAMES
        val button = android.widget.Button(this, null, 0, R.style.SettingsTextButton)
        fun show() { button.text = "Alert sound style: " + names[Prefs.alertSoundStyle(this)].substringBefore(" (") }
        show()
        button.setOnClickListener {
            var picked = Prefs.alertSoundStyle(this)
            MaterialAlertDialogBuilder(this)
                .setTitle("Alert sound style")
                .setSingleChoiceItems(names, picked) { _, which ->
                    picked = which
                    com.rfsentinel.app.util.AlertPlayer.previewStyle(this, which)
                }
                .setPositiveButton("OK") { _, _ -> Prefs.setAlertSoundStyle(this, picked); show() }
                .setNegativeButton("Cancel", null)
                .setOnDismissListener { com.rfsentinel.app.util.AlertPlayer.stopPreview() }
                .show()
        }
        box.addView(button, box.indexOfChild(binding.soundSwitch) + 1)
        info(button, "The sound every alert makes (cameras, over the speed limit, Waze). Classic is the original: sharp beeps, " +
            "or the radar-detector warble when Radar-detector sound is on. Soft chime, Gentle bell, Warm two-tone, Marimba and " +
            "Soft ping are calmer and the same for every alert. No sound leaves the voice and vibration. Each choice plays as you pick it.")
    }

    /** Settings > Voice: a deeper (calmer), normal or higher voice; each choice is spoken. Built in code (binding limit). */
    private fun setupVoicePitch() {
        val box = binding.voiceRateGroup.parent as android.view.ViewGroup
        val label = TextView(this, null, 0, R.style.SettingsLabel).apply { text = "Voice tone" }
        val pitches = listOf("Deeper (calm)" to 0.85f, "Normal" to 1.0f, "Higher" to 1.15f)
        val group = android.widget.RadioGroup(this).apply { orientation = android.widget.RadioGroup.HORIZONTAL }
        val current = Prefs.voicePitch(this)
        val closest = pitches.indices.minByOrNull { kotlin.math.abs(pitches[it].second - current) } ?: 1
        pitches.forEachIndexed { i, (name, _) ->
            group.addView(android.widget.RadioButton(this).apply { id = View.generateViewId(); text = name; isChecked = i == closest })
        }
        group.setOnCheckedChangeListener { g, id ->
            val i = (0 until g.childCount).firstOrNull { g.getChildAt(it).id == id } ?: return@setOnCheckedChangeListener
            Prefs.setVoicePitch(this, pitches[i].second)
            com.rfsentinel.app.util.AlertPlayer.testVoice(this, binding.shortVoiceSwitch.isChecked)
        }
        val at = box.indexOfChild(binding.voiceRateGroup) + 1
        box.addView(label, at)
        box.addView(group, at + 1)
    }

    private fun setupOverSpeed() {
        val section = binding.sectionCameras
        var at = section.indexOfChild(binding.speedCameraSwitch) + 1
        val range = com.rfsentinel.app.limits.OverSpeed.DELTA_RANGE
        val label = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun show(kmh: Int) { label.text = "Warn when over by: $kmh km/h" }
        val delta = slider(range.first, range.last, Prefs.overSpeedDeltaKmh(this), 1,
            "How far over the speed limit before warning, in km/h", { "$it km/h" }) { Prefs.setOverSpeedDeltaKmh(this, it) }
        delta.addOnChangeListener { _, value, _ -> show(value.toInt()) }
        show(delta.value.toInt())
        val minLabel = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun showMin(kmh: Int) { minLabel.text = if (kmh == 0) "Don't warn below: off (always warn)" else "Don't warn below: $kmh km/h" }
        val minRange = com.rfsentinel.app.limits.OverSpeed.MIN_SPEED_RANGE
        val minSpeed = slider(minRange.first, minRange.last, Prefs.overSpeedMinKmh(this), 5,
            "No over-speed warning below this speed, in km/h; 0 for always", { if (it == 0) "Off" else "$it km/h" }) { Prefs.setOverSpeedMinKmh(this, it) }
        minSpeed.addOnChangeListener { _, value, _ -> showMin(value.toInt()) }
        showMin(minSpeed.value.toInt())
        fun enable(on: Boolean) {
            delta.isEnabled = on; label.alpha = if (on) 1f else 0.5f
            minSpeed.isEnabled = on; minLabel.alpha = if (on) 1f else 0.5f
        }
        val sw = SwitchMaterial(this).apply {
            text = "Warn when over the speed limit"
            bindLive(Prefs.overSpeedAlerts(this@SettingsActivity)) { on -> Prefs.setOverSpeedAlerts(this@SettingsActivity, on); enable(on) }
        }
        enable(sw.isChecked)
        section.addView(sw, at++)
        section.addView(label, at++)
        section.addView(delta, at++)
        section.addView(minLabel, at++)
        section.addView(minSpeed, at++)
        // Slow down siren for: which kinds of spot sound it. Built here: the screen's layout has no room left for view ids.
        val sirenLabel = TextView(this, null, 0, R.style.SettingsLabel).apply {
            text = "Slow down siren for"
            setPadding(dp(24), paddingTop, paddingRight, paddingBottom)
        }
        val sirenFor = CloseSource.entries.map { source ->
            SwitchMaterial(this).apply {
                text = when (source) {
                    CloseSource.SPEED_CAMERA -> "Speed cameras"
                    CloseSource.RED_LIGHT_CAMERA -> "Red-light cameras"
                    CloseSource.WAZE_POLICE -> "Waze police"
                    CloseSource.SCHOOL_ZONE -> "School zones"
                }
                bindLive(Prefs.closeWarningFor(this@SettingsActivity, source)) { Prefs.setCloseWarningFor(this@SettingsActivity, source, it) }
            }
        }
        fun sirenEnable(on: Boolean) { sirenFor.forEach { it.isEnabled = on }; sirenLabel.alpha = if (on) 1f else 0.5f }
        val close = SwitchMaterial(this).apply {
            text = "Loud warning if speeding 5 s before a camera or police"
            bindLive(Prefs.closeWarning(this@SettingsActivity)) { on -> Prefs.setCloseWarning(this@SettingsActivity, on); sirenEnable(on) }
        }
        sirenEnable(close.isChecked)
        section.addView(close, at++)
        info(close, "A second warning, about 5 seconds before a speed or red-light camera, a police report from Waze " +
            "(including their mobile speed cameras) or a school zone that already warned, if you are still over the limit by " +
            "more than the margin above. Which of these sound it is chosen just below. The limit is the camera's own when " +
            "it's mapped, else the road's. It's a loud siren, unlike every other alert, whatever alert sound you chose, then " +
            "\"Slow down!\". Only the mute or snooze keeps it quiet.")
        section.addView(sirenLabel, at++)
        info(sirenLabel, "Which spots the loud \"Slow down!\" warning sounds for. Turn one off and that spot still gets its " +
            "own alert as before (banner, voice, map), just no siren when you're still speeding near it. A speed or red-light " +
            "camera inside a school zone is still a camera: the camera switch decides. Waze police includes their mobile " +
            "speed cameras. School zones are off unless you turn them on.")
        for (sw in sirenFor) section.addView(sw, at++, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT).apply { marginStart = dp(24) })
        val test = android.widget.Button(this, null, 0, R.style.SettingsTextButton).apply {
            text = "Test loud warning"
            setOnClickListener {
                com.rfsentinel.app.ui.CenterAlert.show(this@SettingsActivity, com.rfsentinel.app.ui.CenterAlert.Kind.URGENT, "Slow down!", "Speed camera ahead · limit 60 km/h")
                com.rfsentinel.app.util.AlertPlayer.urgent(this@SettingsActivity, "Slow down! Speed camera", "close:test:" + System.currentTimeMillis()) }
        }
        section.addView(test, at++)
        val tolLabel = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun showTol(m: Int) { tolLabel.text = "Counts as on my road within: $m m" }
        val tol = slider(Prefs.ON_ROAD_RANGE.first, Prefs.ON_ROAD_RANGE.last, Prefs.onRoadToleranceM(this), 10,
            "How far from your road a camera or police report can be and still count as on it, in metres", { "$it m" }) {
            Prefs.setOnRoadToleranceM(this, it) }
        tol.addOnChangeListener { _, value, _ -> showTol(value.toInt()) }
        showTol(tol.value.toInt())
        val onRoad = SwitchMaterial(this).apply {
            text = "Voice only for alerts on my road"
            bindLive(Prefs.voiceOnlyOnRoad(this@SettingsActivity)) { on ->
                Prefs.setVoiceOnlyOnRoad(this@SettingsActivity, on); tol.isEnabled = on; tolLabel.alpha = if (on) 1f else 0.5f }
        }
        tol.isEnabled = onRoad.isChecked; tolLabel.alpha = if (onRoad.isChecked) 1f else 0.5f
        section.addView(onRoad, at++)
        info(onRoad, "A speed or red-light camera, or a Waze police report, that isn't on the road you're driving - down a " +
            "cross street, on a parallel road - still shows: banner, map and the yellow rings. But it says nothing and gets " +
            "no loud warning. If you turn into its road, it speaks then. Your road ahead comes from the map's streets (or, " +
            "until they've loaded, a narrow strip along your heading). A red-light camera with no known direction counts " +
            "whenever it's within the distance below of your road, as it may watch your lane at the intersection.")
        section.addView(tolLabel, at++)
        section.addView(tol, at++)
        at = setupCenterAlert(section, at)
        val schoolAlerts = SwitchMaterial(this).apply {
            text = "School zone alerts"
            bindLive(Prefs.schoolZoneAlerts(this@SettingsActivity)) { Prefs.setSchoolZoneAlerts(this@SettingsActivity, it) }
        }
        section.addView(schoolAlerts, at++)
        info(schoolAlerts, "Warns as you approach or enter a NSW school zone while it's running: its hours (usually 8:00-9:30 am " +
            "and 2:30-4:00 pm) on school days only (staff development days count), not in the school holidays or on public holidays. " +
            "Speeding into one can also get the loud \"Slow down!\" warning: turn on School zones under Slow down siren " +
            "for (off by default). The zones are fetched from Transport for NSW monthly; the " +
            "term dates are the NSW Department of Education's. If they ever run out, zones count as running every weekday.")
        val schoolMap = SwitchMaterial(this).apply {
            text = "Show school zones on the map"
            bindLive(Prefs.showSchoolZones(this@SettingsActivity)) { Prefs.setShowSchoolZones(this@SettingsActivity, it) }
        }
        section.addView(schoolMap, at++)
        info(schoolMap, "Amber while running, faint with a dashed edge otherwise; zoom in to see them and their limit. Tap one " +
            "for its times, whether it's running now and the term dates.")
        val schoolStatus = TextView(this, null, 0, R.style.SettingsLabel).apply {
            setPadding(dp(24), paddingTop, paddingRight, paddingBottom)
            text = com.rfsentinel.app.limits.SchoolZones.status
        }
        section.addView(schoolStatus, at)
        com.rfsentinel.app.limits.SchoolZones.start(this)
        com.rfsentinel.app.alpr.CameraUpdate.start(this) // the built-in camera list's monthly refresh
        schoolStatus.postDelayed({ schoolStatus.text = com.rfsentinel.app.limits.SchoolZones.status }, 3_000)
    }

    /** Settings for the centre alert box ([com.rfsentinel.app.ui.CenterAlert]); returns the next index in [section]. */
    private fun setupCenterAlert(section: android.view.ViewGroup, start: Int): Int {
        var at = start
        val ca = com.rfsentinel.app.ui.CenterAlert
        val colors = com.rfsentinel.app.ui.CENTER_ALERT_COLORS
        val secLabel = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun showSec(s: Int) { secLabel.text = "Box shows for: $s s" }
        val secs = slider(Prefs.CENTER_ALERT_S_RANGE.first, Prefs.CENTER_ALERT_S_RANGE.last, Prefs.centerAlertSeconds(this), 1,
            "How long the centre alert box stays, in seconds", { "$it s" }) { Prefs.setCenterAlertSeconds(this, it) }
        secs.addOnChangeListener { _, value, _ -> showSec(value.toInt()) }
        showSec(secs.value.toInt())
        val wLabel = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun showW(p: Int) { wLabel.text = "Box width: $p% of the screen" }
        val wSlider = slider(Prefs.CENTER_ALERT_W_RANGE.first, Prefs.CENTER_ALERT_W_RANGE.last, Prefs.centerAlertWidthPct(this), 2,
            "Width of the centre alert box, in percent of the screen", { "$it%" }) { Prefs.setCenterAlertWidthPct(this, it) }
        wSlider.addOnChangeListener { _, value, _ -> showW(value.toInt()) }
        showW(wSlider.value.toInt())
        val hLabel = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun showH(p: Int) { hLabel.text = if (p < Prefs.CENTER_ALERT_H_RANGE.first) "Box height: fits the text" else "Box height: $p% of the screen" }
        // 10 on the slider = "fits the text" (stored as 0).
        val hSlider = slider(Prefs.CENTER_ALERT_H_RANGE.first - 5, Prefs.CENTER_ALERT_H_RANGE.last, Prefs.centerAlertHeightPct(this)
            .let { if (it == 0) Prefs.CENTER_ALERT_H_RANGE.first - 5 else it }, 5,
            "Height of the centre alert box, in percent of the screen; lowest fits the text",
            { if (it < Prefs.CENTER_ALERT_H_RANGE.first) "Fit" else "$it%" }) { Prefs.setCenterAlertHeightPct(this, it) }
        hSlider.addOnChangeListener { _, value, _ -> showH(value.toInt()) }
        showH(hSlider.value.toInt())
        // Seeing is easier than guessing: the box shows as the slider is let go.
        val preview = object : com.google.android.material.slider.Slider.OnSliderTouchListener {
            override fun onStartTrackingTouch(s: com.google.android.material.slider.Slider) {}
            override fun onStopTrackingTouch(s: com.google.android.material.slider.Slider) {
                ca.show(this@SettingsActivity, com.rfsentinel.app.ui.CenterAlert.Kind.CAMERA, "Speed camera ahead", "Limit 60 km/h") }
        }
        wSlider.addOnSliderTouchListener(preview); hSlider.addOnSliderTouchListener(preview)
        val tLabel = TextView(this, null, 0, R.style.SettingsLabel).apply { setPadding(dp(24), paddingTop, paddingRight, paddingBottom) }
        fun showT(p: Int) { tLabel.text = "Box text size: $p%" }
        val tSlider = slider(Prefs.CENTER_ALERT_TEXT_RANGE.first, Prefs.CENTER_ALERT_TEXT_RANGE.last, Prefs.centerAlertTextPct(this), 10,
            "Text size in the centre alert box, in percent of normal", { "$it%" }) { Prefs.setCenterAlertTextPct(this, it) }
        tSlider.addOnChangeListener { _, value, _ -> showT(value.toInt()) }
        showT(tSlider.value.toInt())
        tSlider.addOnSliderTouchListener(preview)
        val colorBtns = com.rfsentinel.app.ui.CenterAlert.Kind.entries.map { kind ->
            android.widget.Button(this, null, 0, R.style.SettingsTextButton).apply {
                fun showColor() {
                    val c = Prefs.centerAlertColor(this@SettingsActivity, kind)
                    val name = colors.firstOrNull { it.second == c }?.first ?: "Custom"
                    text = "${kind.label}: $name"
                    setCompoundDrawablesRelativeWithIntrinsicBounds(android.graphics.drawable.GradientDrawable().apply {
                        shape = android.graphics.drawable.GradientDrawable.OVAL; setColor(c); setSize(dp(18), dp(18))
                        setStroke(dp(1), 0x66FFFFFF) }, null, null, null)
                    compoundDrawablePadding = dp(10)
                }
                showColor()
                setOnClickListener {
                    val cur = colors.indexOfFirst { it.second == Prefs.centerAlertColor(this@SettingsActivity, kind) }
                    MaterialAlertDialogBuilder(this@SettingsActivity).setTitle(kind.label)
                        .setSingleChoiceItems(colors.map { it.first }.toTypedArray(), cur) { d, i ->
                            Prefs.setCenterAlertColor(this@SettingsActivity, kind, colors[i].second); showColor(); d.dismiss()
                            ca.show(this@SettingsActivity, kind, "Colour: " + colors[i].first, kind.label)
                        }
                        .setNegativeButton(android.R.string.cancel, null).show()
                }
            }
        }
        val test = android.widget.Button(this, null, 0, R.style.SettingsTextButton).apply {
            text = "Test centre box"
            setOnClickListener { ca.show(this@SettingsActivity, com.rfsentinel.app.ui.CenterAlert.Kind.CAMERA, "Speed camera ahead", "Limit 60 km/h") }
        }
        val parts = listOf<View>(secLabel, secs, wLabel, wSlider, hLabel, hSlider, tLabel, tSlider) + colorBtns + test
        fun enable(on: Boolean) { parts.forEach { it.isEnabled = on; it.alpha = if (on) 1f else 0.5f } }
        val sw = SwitchMaterial(this).apply {
            text = "Centre alert box"
            bindLive(Prefs.centerAlert(this@SettingsActivity)) { on -> Prefs.setCenterAlert(this@SettingsActivity, on); enable(on) }
        }
        enable(sw.isChecked)
        section.addView(sw, at++)
        info(sw, "A big box in the middle of the screen for every alert - cameras, Waze reports, over the speed limit, " +
            "school zones - on top of the notification, banner and voice. It shows only while this app is on screen. " +
            "The distance counts down live (over the limit: your speed). The loud \"Slow down!\" warning flashes and edges " +
            "the screen in red. Tap the box to close it early; the map underneath still works.")
        parts.forEach { section.addView(it, at++) }
        return at
    }

    private fun detectRow(sw: SwitchMaterial, info: String? = null, title: String? = null, fold: View? = null): View {
        val slot = fold ?: foldIcon().apply { visibility = View.INVISIBLE; importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO }
        if (info == null) return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(sw, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(slot)
        }
        // The label leaves the switch so the ⓘ can sit right after its text; tapping the label still flips the switch.
        val name = sw.text.toString()
        val label = android.widget.TextView(this).apply {
            text = name
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, sw.textSize)
            setTextColor(sw.textColors)
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setOnClickListener { sw.toggle() }
        }
        sw.text = null
        sw.contentDescription = name
        val icon = infoIcon(info) { title ?: name }
        return object : android.widget.LinearLayout(this) {
            override fun onMeasure(widthSpec: Int, heightSpec: Int) {
                // A long label wraps before the ⓘ, switch and ▾, instead of pushing them off the row.
                val free = MeasureSpec.getSize(widthSpec) - paddingLeft - paddingRight
                var rest = 0
                for (v in listOf(icon, sw, slot)) { measureChild(v, widthSpec, heightSpec); rest += v.measuredWidth }
                label.maxWidth = (free - rest).coerceAtLeast(0)
                super.onMeasure(widthSpec, heightSpec)
            }
        }.apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(label)
            addView(icon)
            addView(View(this@SettingsActivity), android.widget.LinearLayout.LayoutParams(0, 0, 1f))
            addView(sw)
            addView(slot)
        }
    }

    /** The ▾ that opens a category's alert chips, styled like an ⓘ. */
    private fun foldIcon() = android.widget.TextView(this).apply {
        val dp = resources.displayMetrics.density
        text = "▾"; textSize = 18f; alpha = 0.7f
        gravity = android.view.Gravity.CENTER
        minWidth = (36 * dp).toInt()
        setPadding((6 * dp).toInt(), (8 * dp).toInt(), (6 * dp).toInt(), (8 * dp).toInt())
        setBackgroundResource(android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }.resourceId)
    }

    /** Puts an ⓘ at the end of [view]'s row, where it already sits. */
    private fun info(view: View, text: String, title: String? = null) {
        val parent = view.parent as? android.view.ViewGroup ?: return
        val at = parent.indexOfChild(view)
        val lp = view.layoutParams
        parent.removeViewAt(at)
        parent.addView(infoRow(view, text, title), at, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            (lp as? android.view.ViewGroup.MarginLayoutParams)?.let { setMargins(it.leftMargin, it.topMargin, it.rightMargin, it.bottomMargin) }
        })
    }

    /**
     * The unit after a number field ("min", "s", "m", "days"), so the label doesn't have to say it. Given [widest], the
     * unit takes that one's width, so fields of a grid with different units line up.
     */
    private fun withUnit(field: android.widget.EditText, unit: String, widest: String = unit) {
        val parent = field.parent as? android.view.ViewGroup ?: return
        val at = parent.indexOfChild(field)
        val lp = field.layoutParams
        parent.removeViewAt(at)
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            addView(field, android.widget.LinearLayout.LayoutParams(0, -2, 1f))
            addView(android.widget.TextView(this@SettingsActivity).apply {
                text = unit; alpha = 0.75f
                val pad = (8 * resources.displayMetrics.density).toInt()
                setPadding(pad, 0, pad, 0)
                minWidth = kotlin.math.ceil(paint.measureText(widest)).toInt() + 2 * pad
            })
        }
        parent.addView(row, at, lp)
    }

    /** "Probable" with a small "recommended" after it. */
    private fun tagged(main: String, tag: String): CharSequence = android.text.SpannableStringBuilder(main).apply {
        append("   ")
        val start = length
        append(tag)
        setSpan(android.text.style.RelativeSizeSpan(0.8f), start, length, 0)
        setSpan(android.text.style.StyleSpan(android.graphics.Typeface.ITALIC), start, length, 0)
    }

    /** A long title split in the label and its details: "Waze reports (online: ...)" -> "Waze reports" and "Online: ...". */
    private fun splitTitle(t: String): Pair<String, String?> {
        val p = t.indexOf(" (")
        if (p > 0 && t.endsWith(")")) return t.substring(0, p) to t.substring(p + 2, t.length - 1).replaceFirstChar { it.uppercase() }
        val c = t.indexOf(": ")
        if (c > 0) return t.substring(0, c) to t.substring(c + 2).replaceFirstChar { it.uppercase() }
        return t to null
    }

    /** The ⓘ of the settings laid out in the layout file, and the units beside their number fields. */
    private fun addDetails() {
        info(binding.autoUpdateSwitch, "When ESMER TRAFFIC opens, it asks GitHub whether a newer release is out. Off: nothing is sent until you tap Check for updates.")
        info(binding.prereleaseSwitch, "Update checks also offer prerelease builds: test versions published on GitHub before " +
            "a full release, with the newest features and more bugs. Off: only full releases are offered.")
        info(binding.discreetSwitch, "Hides what was detected on the lock screen and in notifications.")
        info(binding.fullscreenSwitch, "Hides the status bar and Android's navigation bar for more room. Swipe from the edge of the screen to see them for a moment.")
        info(binding.screenLabel, "Always on: the screen never turns off while ESMER TRAFFIC is open.\n\nOn while charging: stays on in the car or on a desk (recommended).\n\nNormal: turns off like any other app.")
        info(binding.rotationLabel, "Normal follows the phone's auto-rotate.\n\nAuto-rotate, upside down too: also turns upside down, which phones like the Pixel never do on their own.\n\nAlways upside down: the USB-C port at the top, for an antenna or adapter plugged in.")
        info(binding.bannerLabel, "A picture across the header of the styled themes (a logo or artwork you own). Your custom themes have their own banner, set in the theme maker.")
        info(binding.carAutoSwitch, "Starts scanning when the phone connects to Android Auto, and stops when you leave.")
        info(binding.carMessagesSwitch, "While the phone is on Android Auto, each alert shows on the car screen as a message " +
            "from ESMER TRAFFIC, with a notification sound from the car. Turn this off to keep the car screen clear: the alert " +
            "sound, the spoken alert and the app's own car screens still work, and nothing goes to the phone's notifications either.")
        info(binding.thresholdLabel, "Weak: every match, more false alarms.\n\nProbable: recommended.\n\nStrong only: the fewest alerts.")
        binding.thresholdMedium.text = tagged("Probable", "recommended")
        info(binding.alertVolumeLabel, "Which volume the alert sounds and the alert voice follow on the phone. " +
            "Navigation is the volume Maps' directions use (on most phones the media volume), and music dips under it. " +
            "Alarm is often the loudest.\n\nSilent, vibrate and Do Not Disturb still mute alerts. In the car they always " +
            "play through the car's speakers.")
        info(binding.detectorSoundSwitch, "Alerts use radar-detector tones (Ka, K and X) and say \"GPS connected\" when the first GPS fix comes in.")
        info(binding.gpsVoiceSwitch, "With the radar-detector sound: says \"GPS connected\" when the GPS locks, and again when it comes back after losing the fix.")
        info(binding.shortVoiceSwitch, "\"Police\", \"Speed camera, 50\" instead of whole sentences.")
        info(binding.bubbleSwitch, "A small bubble over other apps (Waze, Google Maps...) showing the threat level. Needs \"Display over other apps\".")
        info(binding.floatingMapSwitch, "A small map over other apps, centred on you, with the same cameras and Waze reports as ESMER TRAFFIC's map. It always uses OpenFreeMap: a window this small has no room for Mapbox's logo and info button.")
        info(binding.mapProviderLabel, "OpenFreeMap: free and open, OpenStreetMap data.\n\nMapbox: Mapbox's Standard map with 3D buildings and day / night light. If Mapbox refuses the built-in token, add your own free one with Your Mapbox token.\n\nThe floating mini map and the Android Auto map always use OpenStreetMap maps.")
        info(binding.mapAutoRecenterSwitch, "While you drive, the map goes back to your position once you've left it alone for the time set under it (Re-center after).")
        info(binding.map3dBuildingsSwitch, "Buildings drawn in 3D (on the Mapbox map, also landmarks and trees). Off, buildings stay as flat outlines " +
            "and the map takes a lot less processor work while you drive, which keeps a car screen or a phone cooler. Roads, " +
            "labels and cameras stay the same.")
        info(binding.mapSpeedometerSwitch, "Your speed and the posted limit in a corner of the map; your speed turns red over the limit.")
        info(binding.mapSpeedLimitLiveSwitch, "Shows the posted limit with no destination too, by asking the route server (Valhalla, OpenStreetMap data) about the road you're on. Your position is sent to it.")
        info(binding.autoCamerasSwitch, "Fetches the known cameras (OpenStreetMap) for the area the map shows, as you move it.")
        info(binding.mapCctvSwitch, "Surveillance cameras mapped in OpenStreetMap.")
        info(binding.deflockButton, "Every plate-reader camera in the US and Canada, from DeFlock's OpenStreetMap snapshot. Works offline and refreshes weekly on Wi-Fi.")
        info(binding.disable2gLabel, "2G doesn't check that a tower is real. Turning it off is the best protection against fake cell towers (IMSI catchers).")
        info(binding.cellSecurityLabel, "Android 15 and newer can warn you when a network asks for your phone's identity or turns encryption off.")
    }

    // ---- Search ----------------------------------------------------------------------------

    /** Views tinted as search matches, with the background they had before. */
    private val highlighted = mutableListOf<Pair<View, android.graphics.drawable.Drawable?>>()
    /** Settings the search hid for not matching (shown again when it changes or is cleared). */
    private val searchHidden = mutableListOf<View>()

    /** Radio buttons listed in the order of the choices they stand for. */
    private fun android.widget.RadioGroup.checkIndex(i: Int) = check(getChildAt(i).id)

    private val android.widget.RadioGroup.checkedIndex get() = indexOfChild(findViewById(checkedRadioButtonId))

    /**
     * Settings > Alerts > Normal / Critical alerts volume, under Alert volume: how loud alerts play, 10-100% of that
     * volume ([Prefs.alertLevelNormal], [Prefs.alertLevelCritical]). Saved as it slides; letting go plays an alert at that
     * level. In code: the settings layout's binding is at Java's 255-parameter limit, so it takes no more view ids.
     */
    private fun setupAlertLevels() {
        val box = binding.alertVolumeGroup.parent as? android.view.ViewGroup ?: return
        var at = box.indexOfChild(binding.alertVolumeGroup) + 1
        fun add(critical: Boolean, name: String, spoken: String, help: String) {
            val current = if (critical) Prefs.alertLevelCritical(this) else Prefs.alertLevelNormal(this)
            fun labelText(percent: Int) = "$name: $percent%"
            val label = TextView(this, null, 0, R.style.SettingsLabel).apply { text = labelText(current) }
            val slider = com.google.android.material.slider.Slider(this).apply {
                valueFrom = Prefs.MIN_ALERT_LEVEL.toFloat()
                valueTo = 100f
                stepSize = 10f
                value = ((current + 5) / 10 * 10).coerceIn(Prefs.MIN_ALERT_LEVEL, 100).toFloat()
                contentDescription = spoken
                setLabelFormatter { it.toInt().toString() + "%" }
                addOnChangeListener { _, v, fromUser ->
                    label.text = labelText(v.toInt())
                    if (!fromUser) return@addOnChangeListener
                    if (critical) Prefs.setAlertLevelCritical(this@SettingsActivity, v.toInt())
                    else Prefs.setAlertLevelNormal(this@SettingsActivity, v.toInt())
                }
                addOnSliderTouchListener(object : com.google.android.material.slider.Slider.OnSliderTouchListener {
                    override fun onStartTrackingTouch(slider: com.google.android.material.slider.Slider) {}
                    override fun onStopTrackingTouch(slider: com.google.android.material.slider.Slider) {
                        com.rfsentinel.app.util.AlertPlayer.previewLevel(this@SettingsActivity, critical)
                    }
                })
            }
            box.addView(label, at++)
            box.addView(slider, at++, android.widget.LinearLayout.LayoutParams(
                android.widget.LinearLayout.LayoutParams.MATCH_PARENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
            info(label, help)
        }
        val share = "as a share of the volume chosen under Alert volume (in the car, the car's volume). 100% is full; " +
            "it can't play louder than that volume. "
        add(false, "Normal alerts volume", "How loud normal alerts play, in percent",
            "How loud normal alerts play, " + share + "Normal: Weak and Probable alerts, their sound and voice, and also " +
            "Waze call-outs and spoken status such as 'GPS connected'. Driving " +
            "directions aren't alerts and keep their own volume.\n\nLetting go of the slider plays a Probable alert at that level.")
        add(true, "Critical alerts volume", "How loud critical alerts play, in percent",
            "How loud critical alerts play, " + share + "Critical: Strong alerts (school zones and many camera alerts " +
            "are always Strong), something following you, and the close-warning siren, their sound and voice." +
            "\n\nLetting go of the slider plays a Strong alert at that level.")
    }

    /**
     * Shows or hides a setting for the app's own reasons (a switch turned off, nothing to say...). It
     * also takes the setting off the search's list, so clearing the search leaves it the way this set it.
     */
    private fun View.shownIf(on: Boolean) {
        setTag(R.id.search_hidden, null)
        visibility = if (on) View.VISIBLE else View.GONE
    }
    private lateinit var searchInput: android.widget.EditText

    /** The search field pinned above the scrolling settings (with a clear button). */
    private fun searchBar(): View {
        val dp = resources.displayMetrics.density
        searchInput = android.widget.EditText(this).apply {
            hint = "Search settings"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT
            imeOptions = android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
            setCompoundDrawablesRelativeWithIntrinsicBounds(android.R.drawable.ic_menu_search, 0, 0, 0)
            compoundDrawablePadding = (6 * dp).toInt()
            androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
        }
        val clear = android.widget.TextView(this).apply {
            text = "✕"
            textSize = 18f
            setPadding((12 * dp).toInt(), (8 * dp).toInt(), (12 * dp).toInt(), (8 * dp).toInt())
            contentDescription = "Clear search"
            visibility = View.GONE
            setOnClickListener { searchInput.setText("") }
        }
        // Back only puts the keyboard away (the search stays); the keyboard's search key does too.
        searchInput.setOnEditorActionListener { v, actionId, _ ->
            if (actionId != android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH) return@setOnEditorActionListener false
            getSystemService(android.view.inputmethod.InputMethodManager::class.java)?.hideSoftInputFromWindow(v.windowToken, 0)
            true
        }
        searchInput.doAfterTextChanged {
            val q = it?.toString().orEmpty()
            clear.visibility = if (q.isEmpty()) View.GONE else View.VISIBLE
            filterSettings(q)
        }
        return android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding((16 * dp).toInt(), (4 * dp).toInt(), (4 * dp).toInt(), 0)
            addView(searchInput, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(clear)
            addView(foldAllButton())
        }
    }

    /** Folds every section (or, when all are folded, unfolds them all) and goes back to the top. */
    private fun foldAllButton(): View {
        val dp = resources.displayMetrics.density
        val ripple = android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, it, true) }.resourceId
        return android.widget.TextView(this).apply {
            text = "Collapse all"
            textSize = 14f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary, currentTextColor))
            setPadding((10 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            setBackgroundResource(ripple)
            fun label() {
                val anyOpen = sectionUi.any { it.body.visibility == View.VISIBLE }
                val want = if (anyOpen) "Collapse all" else "Expand all"
                if (text.toString() != want) { text = want; contentDescription = want } // only on a change: setting text lays out again
            }
            setOnClickListener {
                if (searchInput.text.isNotEmpty()) searchInput.setText("")
                val anyOpen = sectionUi.any { it.body.visibility == View.VISIBLE }
                sectionUi.forEach { it.setOpen(!anyOpen) }
                binding.root.scrollTo(0, 0)
                label()
            }
            // Section headers toggled by hand change what the button does.
            post { label() }
            binding.root.viewTreeObserver.addOnGlobalLayoutListener { label() }
        }
    }

    /**
     * Shows only the sections with a setting (or ⓘ text) matching [raw], unfolded, tints the
     * matching settings and scrolls to the first one. Empty: everything back as it was.
     */
    private fun filterSettings(raw: String) {
        restoreOrder()
        highlighted.forEach { (v, bg) -> v.background = bg }
        highlighted.clear()
        searchHidden.forEach { if (it.getTag(R.id.search_hidden) == true) { it.setTag(R.id.search_hidden, null); it.visibility = View.VISIBLE } }
        searchHidden.clear()
        val q = raw.trim().lowercase()
        folds.values.forEach { it.searching(q.isNotEmpty()) }
        radioFolds.forEach { it(q.isNotEmpty()) }
        if (q.isEmpty()) {
            sectionUi.forEach { it.row.visibility = View.VISIBLE; it.divider?.visibility = View.VISIBLE; it.restore() }
            return
        }
        val tint = androidx.core.graphics.ColorUtils.setAlphaComponent(
            com.google.android.material.color.MaterialColors.getColor(binding.root, androidx.appcompat.R.attr.colorPrimary), 0x40)
        var first: View? = null
        val score = HashMap<SectionUi, Int>()
        val firstHit = HashMap<SectionUi, View>()
        for (s in sectionUi) {
            val hits = mutableListOf<View>()
            val nameHits = LinkedHashMap<View, Int>()
            collectMatches(s.body, q, hits, nameHits)
            val show = hits.isNotEmpty() || s.title.lowercase().contains(q) || s.info.lowercase().contains(q)
            s.row.visibility = if (show) View.VISIBLE else View.GONE
            s.divider?.visibility = s.row.visibility
            if (!show) { s.body.visibility = View.GONE; continue }
            score[s] = maxOf(matchScore(s.title, q), nameHits.values.maxOrNull() ?: 0)
            (nameHits.maxByOrNull { it.value }?.key ?: hits.firstOrNull())?.let { firstHit[s] = it }
            s.expand()
            // Only the matching settings, unless the section's own name matches.
            if (hits.isNotEmpty() && !s.title.lowercase().contains(q)) (s.body as? android.view.ViewGroup)?.let { narrow(it, hits, nameHits) }
            for (v in hits) {
                highlighted += v to v.background
                v.background = android.graphics.drawable.ColorDrawable(tint)
            }
        }
        // The best-named settings first, those only their ⓘ mentions last: sections first, then inside them.
        val ordered = sectionUi.sortedByDescending { score[it] ?: 0 }
        if (ordered != sectionUi) reorderSections(ordered)
        for (s in ordered) {
            if (s.row.visibility != View.VISIBLE) continue
            first = firstHit[s] ?: s.row
            s.divider?.visibility = View.GONE // no line above the top section
            break
        }
        val target = first ?: return
        binding.root.post {
            if (isFinishing) return@post
            val content = binding.root.getChildAt(0) as? android.view.ViewGroup ?: return@post
            val r = android.graphics.Rect()
            target.getDrawingRect(r)
            runCatching { content.offsetDescendantRectToMyCoords(target, r) }.onSuccess {
                binding.root.scrollTo(0, maxOf(0, r.top - (24 * resources.displayMetrics.density).toInt()))
            }
        }
    }

    /**
     * Hides the settings in [box] with no match in [hits]. A setting is its label (or switch, check box,
     * button) with what follows it up to the next one: the choices, number field or options under it.
     * A match in the label shows the whole setting; a match further down shows the label and that part,
     * looking inside an options panel for just the matching options. Returns whether anything is left.
     */
    private fun narrow(box: android.view.ViewGroup, hits: List<View>, byName: Map<View, Int> = emptyMap()): Boolean {
        fun holds(v: View, h: View) = generateSequence(h) { it.parent as? View }.any { it === v }
        fun holdsHit(v: View) = hits.any { holds(v, it) }
        fun score(g: List<View>) = byName.entries.filter { (h, _) -> g.any { holds(it, h) } }.maxOfOrNull { it.value } ?: 0
        fun startsSetting(v: View): Boolean = when (v) {
            is android.widget.RadioGroup -> false
            is android.widget.EditText -> false
            is android.widget.TextView -> true // a label, switch, check box or button
            is android.widget.LinearLayout -> v.orientation == android.widget.LinearLayout.HORIZONTAL &&
                v.childCount > 0 && startsSetting(v.getChildAt(0)) // a label or switch with its ⓘ
            else -> false
        }
        fun hide(v: View) {
            if (v.visibility == View.GONE) return
            v.visibility = View.GONE
            v.setTag(R.id.search_hidden, true)
            searchHidden += v
        }
        val groups = mutableListOf<MutableList<View>>()
        for (i in 0 until box.childCount) {
            val c = box.getChildAt(i)
            if (c.visibility == View.GONE) continue
            if (groups.isEmpty() || startsSetting(c)) groups += mutableListOf(c) else groups.last() += c
        }
        var any = false
        for (g in groups) {
            val head = g.first().takeIf { startsSetting(it) }
            if (head != null && holdsHit(head)) { any = true; continue }
            var shown = false
            for (v in g) {
                if (v === head) continue
                val keep = holdsHit(v) && (v !is android.widget.LinearLayout || v is android.widget.RadioGroup ||
                    v.orientation == android.widget.LinearLayout.HORIZONTAL || narrow(v, hits, byName))
                if (keep) shown = true else hide(v)
            }
            if (shown) any = true else head?.let { hide(it) }
        }
        // The best-named settings first.
        if (byName.isNotEmpty()) {
            val moved = groups.sortedByDescending { score(it) }.flatten()
            val rest = (0 until box.childCount).map { box.getChildAt(it) }.filter { it !in moved }
            reorder(box, moved + rest)
        }
        return any
    }

    /** Containers the search reordered, with their children's order before it. */
    private val searchOrder = mutableListOf<Pair<android.view.ViewGroup, List<View>>>()

    /** Puts [box]'s children in the order [kids], remembering the old one for [restoreOrder]. */
    private fun reorder(box: android.view.ViewGroup, kids: List<View>) {
        val before = (0 until box.childCount).map { box.getChildAt(it) }
        if (before == kids) return
        if (searchOrder.none { it.first === box }) searchOrder += box to before
        box.removeAllViews()
        kids.forEach { box.addView(it) }
    }

    private fun restoreOrder() {
        searchOrder.asReversed().forEach { (box, kids) -> box.removeAllViews(); kids.forEach { box.addView(it) } }
        searchOrder.clear()
    }

    /** The sections' header rows, dividers and bodies in the order [ordered], where the first of them was. */
    private fun reorderSections(ordered: List<SectionUi>) {
        val parent = sectionUi.first().row.parent as? android.view.ViewGroup ?: return
        val block = { s: SectionUi -> listOfNotNull(s.divider, s.row, s.body).filter { it.parent === parent } }
        val all = ordered.flatMap(block)
        val kids = (0 until parent.childCount).map { parent.getChildAt(it) }
        val at = kids.indexOfFirst { it in all }.takeIf { it >= 0 } ?: return
        val rest = kids.filter { it !in all }
        reorder(parent, rest.take(at) + all + rest.drop(at))
    }

    /** Visible settings under [v] whose label, text or hint contains [q]. */
    private fun collectMatches(v: View, q: String, out: MutableList<View>, byName: MutableMap<View, Int>) {
        if (v is android.view.ViewGroup) {
            for (i in 0 until v.childCount) {
                val c = v.getChildAt(i)
                if (c.visibility == View.VISIBLE) collectMatches(c, q, out, byName)
            }
        } else if (v.tag is InfoText) {
            // An ⓘ that matches: the setting beside it lights up.
            if ((v.tag as InfoText).text.lowercase().contains(q)) ((v.parent as? android.view.ViewGroup)?.getChildAt(0))?.let { if (it !in out) out += it }
        } else if (v is android.widget.TextView) {
            val text = v.text?.toString().orEmpty().lowercase()
            val hint = v.hint?.toString().orEmpty().lowercase()
            if (text.contains(q) || hint.contains(q)) { out += v; byName[v] = maxOf(matchScore(text, q), matchScore(hint, q)) }
        }
    }

    // ---- RTL-SDR radio -------------------------------------------------------------------

    /** Settings > Data > Back up settings: writes the backup where you choose. */
    private val backupPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val ok = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val text = com.rfsentinel.app.util.SettingsBackup.create(this@SettingsActivity)
                    contentResolver.openOutputStream(uri, "wt")!!.use { it.write(text.toByteArray(Charsets.UTF_8)) }
                }.isSuccess
            }
            Toast.makeText(this@SettingsActivity, if (ok) "Settings backed up. API keys and risk acknowledgements are not in the file." else "Couldn't write the file", Toast.LENGTH_LONG).show()
        }
    }

    /** Settings > Data > Restore settings: reads a backup, asks, applies it and restarts the app. */
    private val restorePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        val backup = com.rfsentinel.app.util.SettingsBackup
        val text = runCatching { contentResolver.openInputStream(uri)!!.use { backup.read(it) } }.getOrNull()
        if (text == null) {
            MaterialAlertDialogBuilder(this).setTitle("Not restored").setMessage("Couldn't read that file, or it is too big for a settings backup.").setPositiveButton("OK", null).show()
            return@registerForActivityResult
        }
        val found = when (val i = backup.inspect(text)) {
            is com.rfsentinel.app.util.SettingsBackup.Inspect.Bad -> {
                MaterialAlertDialogBuilder(this).setTitle("Not restored").setMessage(i.why).setPositiveButton("OK", null).show()
                return@registerForActivityResult
            }
            is com.rfsentinel.app.util.SettingsBackup.Inspect.Ok -> i
        }
        // A box per section: what is ticked is replaced by the file's, the rest is left as it is.
        val chosen = found.sections.toMutableSet()
        val labels = found.sections.map { s ->
            if (s == com.rfsentinel.app.util.SettingsBackup.Section.THEMES) "${s.label}: ${found.themes}" else s.label
        }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle("Restore what? Ticked parts are replaced, then ESMER TRAFFIC restarts")
            .setMultiChoiceItems(labels, BooleanArray(labels.size) { true }) { _, which, on ->
                if (on) chosen += found.sections[which] else chosen -= found.sections[which]
            }
            .setPositiveButton("Restore") { _, _ ->
                if (chosen.isEmpty()) { Toast.makeText(this, "Nothing ticked - nothing restored", Toast.LENGTH_SHORT).show(); return@setPositiveButton }
                when (val r = backup.restore(this, text, chosen)) {
                    is com.rfsentinel.app.util.SettingsBackup.Result.Refused -> MaterialAlertDialogBuilder(this)
                        .setTitle("Not restored").setMessage(r.why).setPositiveButton("OK", null).show()
                    is com.rfsentinel.app.util.SettingsBackup.Result.Restored -> lifecycleScope.launch {
                        restored = true
                        Toast.makeText(this@SettingsActivity, "Restored ${r.count} settings - restarting", Toast.LENGTH_LONG).show()
                        // A fresh start picks everything up (themes, filters, services read their settings at start-up).
                        packageManager.getLaunchIntentForPackage(packageName)?.let {
                            startActivity(it.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_CLEAR_TASK))
                        }
                        Runtime.getRuntime().exit(0)
                    }
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private val freqListPicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val n = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching {
                    val text = contentResolver.openInputStream(uri)?.use { com.rfsentinel.app.sdr.FreqNames.readLimited(it) }.orEmpty()
                    com.rfsentinel.app.sdr.FreqNames.importCsv(this@SettingsActivity, text, "your list")
                }.getOrDefault(-1)
            }
            Toast.makeText(this@SettingsActivity,
                if (n > 0) "$n frequencies imported" else "No frequencies found in that file (needs a frequency column in MHz)",
                Toast.LENGTH_LONG).show()
            updateFreqListText()
        }
    }

    private var pagerFreqField: android.widget.EditText? = null

    /** Adds a file's frequencies to the Pager frequencies list: a CSV as for the frequency list, or the lines Export writes. */
    private val pagerImport = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        lifecycleScope.launch {
            val text = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { contentResolver.openInputStream(uri)?.use { com.rfsentinel.app.sdr.FreqNames.readLimited(it) } }.getOrNull().orEmpty()
            }
            val (merged, added, _) = com.rfsentinel.app.sdr.RadioSettings.addPagerFile(Prefs.pagerFreqs(this@SettingsActivity), text)
            if (added > 0) pagerFreqField?.setText(merged)
            Toast.makeText(this@SettingsActivity, if (added > 0) "$added frequencies added" else "No new frequencies in that file", Toast.LENGTH_LONG).show()
        }
    }

    private val pagerExport = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.CreateDocument("text/plain")) { uri ->
        if (uri == null) return@registerForActivityResult
        val ok = runCatching {
            contentResolver.openOutputStream(uri, "wt")!!.use { it.write(Prefs.pagerFreqs(this).toByteArray(Charsets.UTF_8)) }
        }.isSuccess
        Toast.makeText(this, if (ok) "Pager frequencies saved" else "Couldn't write the file", Toast.LENGTH_LONG).show()
    }

    private var freqListText: android.widget.TextView? = null

    private fun updateFreqListText() {
        val n = com.rfsentinel.app.sdr.FreqNames.importedCount
        freqListText?.text = if (n == 0) "No frequency list imported" else "$n named frequencies imported"
    }

    /** Settings > RTL-SDR radio, built in code; everything is saved as you change it. */
    private fun setupRadioSection() {
        val section = binding.sectionRadio
        var box = section // the open group's body: everything below goes in it
        fun slider(from: Int, to: Int, value: Int, text: (Int) -> String, save: (Int) -> Unit) {
            val l = box.label(text(value))
            box.addView(this@SettingsActivity.slider(from, to, value, description = text(value)) {
                save(it)
                l.text = text(it)
            })
        }
        fun lines(title: String, hint: String, value: String, details: String? = null, save: (String) -> Unit): android.widget.EditText {
            val label = box.label(title).also { if (details != null) info(it, details) }
            return android.widget.EditText(this).apply {
                // The screen reader names the field by its label, not by the example in its hint.
                id = View.generateViewId(); label.labelFor = id
                setText(value); this.hint = hint
                minLines = 2; maxLines = 8; gravity = android.view.Gravity.TOP
                inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE
                androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
                doAfterTextChanged { save(it?.toString().orEmpty()) }
            }.also { box.addView(it) }
        }

        // Groups: the section is long, and only some of its groups apply at a time. Each heading folds what follows it,
        // remembered like the sections; a search opens them all.
        val foldPrefs = getSharedPreferences("settings_sections", MODE_PRIVATE)
        val ripple = android.util.TypedValue().also { theme.resolveAttribute(android.R.attr.selectableItemBackground, it, true) }.resourceId
        fun group(key: String, title: String, openFirst: Boolean = false, details: String? = null): View {
            val whole = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            section.addView(whole)
            val head = whole.label(title).apply {
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(com.rfsentinel.app.ui.ChipStyle.accent(context).first)
                setPadding(0, dp(18), 0, dp(2))
                minHeight = dp(48); gravity = android.view.Gravity.BOTTOM
                setBackgroundResource(ripple)
            }
            if (details != null) info(head, details, title)
            val body = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            whole.addView(body)
            val pref = "radio_$key"
            // Opened from a screen that needs a scan ticked: the scans show, folded or not.
            var open = foldPrefs.getBoolean(pref, openFirst) || (key == "scan" && intent.getStringExtra(EXTRA_SECTION) == SECTION_RADIO)
            fun show(searching: Boolean) {
                val shown = open || searching
                body.shownIf(shown)
                head.text = (if (shown) "▾  " else "▸  ") + title
                head.contentDescription = "$title, ${if (shown) "expanded" else "collapsed"}"
            }
            head.setOnClickListener { open = !open; foldPrefs.edit().putBoolean(pref, open).apply(); show(false) }
            show(false)
            radioFolds += { show(it) }
            box = body
            return whole
        }

        // What the SDR does: any mix; with more than one ticked it takes turns.
        var showSdrOptions: () -> Unit = {}
        group("scan", "Scan with the SDR", true, "Tick what the RTL-SDR or HackRF does while scanning. One SDR hears one thing at a time: " +
            "with more than one ticked it takes turns, and each scan hears nothing while another has its turn. " +
            "Tick only one to give it all the time.")
        fun scan(t: String, on: Boolean, details: String, save: (Boolean) -> Unit) = android.widget.CheckBox(this).apply {
            text = t; isChecked = on
            setOnCheckedChangeListener { _, v -> save(v); showSdrOptions() }
        }.also { box.addView(infoRow(it, details)) }
        val sweepBox = scan("Radio activity sweep", Prefs.sdrSweep(this),
            "Sweeps the radio bands below for strong two-way radio transmissions nearby, by signal strength. A new one gets a " +
            "listen of about half a second: one that decodes as P25 is reported as a P25 radio. Nothing else is decoded. " +
            "Needs Two-way radio turned on.") { Prefs.setSdrSweep(this, it) }
        val adsbBox = scan("ADS-B aircraft receiver", Prefs.sdrAdsb(this),
            "Listens on 1090 MHz for aircraft: police aircraft are found without internet. Needs Police aircraft turned on. " +
            "A 1090 MHz antenna helps; the stock one hears out to about 50 km.") { Prefs.setSdrAdsb(this, it) }
        val p25Box = scan("P25 control channel", Prefs.sdrP25(this),
            "Experimental. Finds the P25 trunked-radio control channel here (on the bands to search, below; used in the United States and Canada) and " +
            "follows it: which talkgroups get a channel, and when (Tools › P25 talkgroups). Voice is only played with Listen to P25 voice, below. " +
            "Needs Two-way radio turned on. On by default when your region is the United States or Canada. Receiving radio " +
            "signalling is legal in many places but not all, and some forbid it in a vehicle or passing on what you hear: " +
            "check the law where you are.") { Prefs.setSdrP25(this, it) }
        val pagerBox = scan("Pager messages", Prefs.sdrPager(this),
            "Experimental. Finds paging channels and decodes POCSAG and FLEX pages (Tools › Pager messages). Pages stay in the " +
            "phone's memory: never saved, exported or sent, and gone when the app closes or you untick this. Pages can hold " +
            "private or medical details. Canada, the United States and many other places restrict using or passing on " +
            "messages you intercept, and some forbid listening at all: check the law where you are. " +
            "Needs Two-way radio turned on.") {
            Prefs.setSdrPager(this, it)
            if (!it) com.rfsentinel.app.sdr.SdrRadio.pagerLog.clear()
        }
        val tpmsBox = scan("Tire sensors", Prefs.sdrTpms(this),
            "Experimental. Listens on 315 and 433.92 MHz for the tire-pressure sensors every car's wheels send while driving. " +
            "The same sensor heard with you at three places or more is a car following you. The first " +
            "sensors to do that are taken as your own car's and never alert: use Forget my car's tire sensors after new tires " +
            "or another car. Sensor IDs stay on this phone, out of logs and backups, except a following car's in its alert. Needs Two-way radio " +
            "turned on.") { Prefs.setSdrTpms(this, it) }
        scan("Stay on activity", Prefs.sdrStay(this),
            "With more than one scan ticked, a scan that hears something keeps the SDR instead of handing it to the next one: " +
            "P25 calls or radios, a police aircraft in alert range, a page, a car following you, or a P25 radio found by the sweep. " +
            "It moves on 30 s after it goes quiet, and after 10 min at most so the other scans still get a turn.") { Prefs.setSdrStay(this, it) }
        val stayRow = box.getChildAt(box.childCount - 1)
        // Each ticked scan's own turn length, shown while it shares the SDR.
        val turnViews = listOf(sweepBox to com.rfsentinel.app.sdr.SdrRadio.Mode.SWEEP, adsbBox to com.rfsentinel.app.sdr.SdrRadio.Mode.ADSB,
            p25Box to com.rfsentinel.app.sdr.SdrRadio.Mode.P25, pagerBox to com.rfsentinel.app.sdr.SdrRadio.Mode.PAGER,
            tpmsBox to com.rfsentinel.app.sdr.SdrRadio.Mode.TPMS).map { (ticked, m) ->
            slider(30, 300, Prefs.sdrTurnS(this, m), { "Time for ${m.label}: $it s" }) { Prefs.setSdrTurnS(this, m, it) }
            info(box.getChildAt(box.childCount - 2), "With more than one scan ticked, the SDR gives ${m.label} this long before the next scan takes " +
                "its turn. Longer misses less of it; shorter comes back to the other scans sooner.",
                "Time for ${m.label}")
            ticked to listOf(box.getChildAt(box.childCount - 2), box.getChildAt(box.childCount - 1))
        }
        box.addView(com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Forget my car's tire sensors"
            setOnClickListener {
                Prefs.forgetTpmsOwn(this@SettingsActivity)
                android.widget.Toast.makeText(this@SettingsActivity, "Your car's tire sensors will be learned again", android.widget.Toast.LENGTH_SHORT).show()
            }
        })
        val sweepGroup = group("sweep", "Radio sweep")
        slider(com.rfsentinel.app.sdr.RadioWatch.MIN_SNR_SETTING, com.rfsentinel.app.sdr.RadioWatch.MAX_SNR_SETTING, Prefs.radioMinSnr(this),
            { "Sensitivity: $it dB above the noise" }) {
            Prefs.setRadioMinSnr(this, it)
        }
        info(box.getChildAt(box.childCount - 2), "A radio is reported once its signal is this far above the noise. Lower hears farther, with more false alarms. " +
            "Below about 10 dB the noise's own flicker sets off some alerts: good for testing how far a known radio carries " +
            "(a fire station's TETRA, say), noisy for everyday use.", "Sensitivity")
        box.label("Bands to sweep")
        val off = Prefs.radioBandsOff(this).toMutableSet()
        for ((key, band) in com.rfsentinel.app.sdr.RadioSettings.BUILT_IN) {
            box.addView(android.widget.CheckBox(this).apply {
                text = "%s · %.1f-%.1f MHz".format(java.util.Locale.US, band.label, band.startHz / 1e6, band.endHz / 1e6)
                isChecked = key !in off
                setOnCheckedChangeListener { _, on ->
                    if (on) off -= key else off += key
                    Prefs.setRadioBandsOff(this@SettingsActivity, off.toSet())
                }
            })
        }
        lines("Your own bands", "380-400 TETRA\n220-222", Prefs.radioCustomBands(this), "One per line, in MHz, with an optional name.") { Prefs.setRadioCustomBands(this, it) }
        lines("Never report these ranges", "462-469 business band\n151.8-152.0", Prefs.radioExcluded(this), "One per line, in MHz.") { Prefs.setRadioExcluded(this, it) }
        val watched = lines("Watch these frequencies", "154.4300 County fire dispatch\n460.125", Prefs.radioTargets(this),
            "Always reported when active, whatever the sensitivity. One per line, in MHz, with an optional name.") { Prefs.setRadioTargets(this, it) }
        box.toggle("Say the frequency", Prefs.radioSpeakFreq(this), "Says the frequency (and its name) instead of \"Radio transmitting nearby\".") { Prefs.setRadioSpeakFreq(this, it) }
        box.toggle("Play voice transmissions", Prefs.radioListen(this),
            "Experimental. When the sweep hears a new transmission, the SDR tunes to it and plays the voice through the speaker, " +
            "headphones or car like other audio, then sweeps on once it goes quiet (at most 1 minute). Walkie-talkies and other " +
            "analog radios, and P25 radios that aren't encrypted. Encrypted and other digital radios can't be played. Not while " +
            "the radio waterfall is open. Listening to radio calls is not allowed everywhere: check the law where you are.") {
            Prefs.setRadioListen(this, it); com.rfsentinel.app.sdr.SdrRadio.sweepListen = it
        }
        box.toggle("Record voice transmissions", Prefs.radioRecord(this),
            "Experimental. Like Play voice transmissions, without the sound: each new transmission is tuned to and kept until it " +
            "goes quiet, to listen to later in Tools › Voice history, with its text when Transcribe saved voice is on. The sweep " +
            "waits meanwhile, as when playing. The last ${com.rfsentinel.app.sdr.P25Record.CALLS_KEEP} calls and transmissions are " +
            "kept, about 4 MB per minute of walkie-talkie voice. Recording radio calls is not allowed everywhere: check the law where you are.") {
            Prefs.setRadioRecord(this, it); com.rfsentinel.app.sdr.SdrRadio.sweepRecord = it
        }
        box.toggle("Detect cellular transmitters", Prefs.radioCellOn(this),
            "Experimental. Watches the phone / modem side of the LTE bands (uplink) for a transmitter travelling near you: a vehicle modem, a " +
            "Cradlepoint-style router, a camera with a SIM. Energy only, nothing decoded. Adds time to each sweep; " +
            "a phone counts too, so it is a weak sign on its own.") { Prefs.setRadioCellOn(this, it) }
        box.toggle("Detect TETRA radios", Prefs.radioTetraOn(this),
            "Watches 380-385 MHz, where emergency-service TETRA handsets transmit in Europe and many other countries. " +
            "A handset sends short time-slot bursts; that rhythm marks it as a TETRA radio. Energy only: TETRA is encrypted " +
            "and nothing is decoded. On by default when the phone's region is in Europe.\n\n" +
            "A second SDR plugged in (through a powered USB hub) watches this band nonstop on its own while the first keeps sweeping; " +
            "a third takes the other half, so no burst is missed.\n\n" +
            "Antenna: vertical, ideally on the roof. A telescopic or whip antenna about 19.5 cm long is a quarter wave for 380-385 MHz. " +
            "Two RTL-SDRs share one antenna through a 2-way splitter.\n\n" +
            "The sensitivity setting never asks more than ${com.rfsentinel.app.sdr.RadioWatch.TETRA_CAP_DB} dB above the noise of a " +
            "TETRA burst: the burst rhythm already keeps false alarms out.") {
            Prefs.setRadioTetraOn(this, it); com.rfsentinel.app.sdr.SdrRadio.tetraSettingsChanged()
        }
        box.toggle("TETRA only", Prefs.radioTetraOnly(this),
            "Every SDR watches 380-385 MHz nonstop and the other SDR scans pause: a dedicated TETRA detector. With two RTL-SDRs on a " +
            "splitter each watches half of the band, so no burst is missed; one alone swaps halves every 2 s. Needs Detect TETRA radios.") {
            Prefs.setRadioTetraOnly(this, it); com.rfsentinel.app.sdr.SdrRadio.tetraSettingsChanged()
        }
        box.toggle("City mode", Prefs.radioTetraCity(this),
            "TETRA counts only stronger bursts, so radios streets away stay quiet in town. Off: Highway, the most sensitive, " +
            "for open roads (up to about 1 km with a roof antenna).") {
            Prefs.setRadioTetraCity(this, it)
            if (com.rfsentinel.app.sdr.SdrRadio.running) com.rfsentinel.app.sdr.SdrRadio.config = com.rfsentinel.app.sdr.RadioSettings.config(this)
        }
        box.toggle("TETRA beeps", Prefs.radioTetraBeep(this),
            "Beeps while a TETRA radio is heard, faster as it gets closer, with the TETRA bar on the main screen.") { Prefs.setRadioTetraBeep(this, it) }
        box.toggle("Detect DMR radios", Prefs.radioDmrOn(this),
            "Experimental. On the VHF and UHF bands, marks a handset sending DMR's 60 ms time-slot bursts. Energy only, nothing " +
            "decoded. Businesses use DMR too, and a P25 Phase 2 radio looks the same, so it is a weak sign on its own. " +
            "NXDN has no time slots and can't be told apart. Adds time to each sweep.") { Prefs.setRadioDmrOn(this, it) }
        slider(0, 20, Prefs.radioTrendDb(this), { if (it == 0) "Closer / moving away: off" else "Say \"getting closer\" / \"moving away\" when the signal changes by $it dB" }) {
            Prefs.setRadioTrendDb(this, it)
        }
        slider(1, 50, Prefs.radioMatchKhz(this), { "A hit takes a frequency's name within ± $it kHz" }) { Prefs.setRadioMatchKhz(this, it) }
        val p25Group = group("p25", "P25")
        info(box.label("Bands to search"), "Where the SDR looks for a P25 control channel. Most systems are on 700 and 800 MHz; " +
            "some state, county and federal ones on VHF or UHF. Each band ticked adds time to a search. Control channels found " +
            "before, and the ones the site names, are tried first.", "Bands to search")
        val p25Bands = Prefs.p25Bands(this).toMutableSet()
        for (band in com.rfsentinel.app.sdr.P25Hunt.ALL_BANDS) {
            box.addView(android.widget.CheckBox(this).apply {
                text = "%s · %.0f-%.0f MHz".format(java.util.Locale.US, band.label, band.range.first / 1e6, band.range.last / 1e6)
                isChecked = band.key in p25Bands
                setOnCheckedChangeListener { v, on ->
                    // At least one band: the last one stays ticked.
                    if (!on && p25Bands == setOf(band.key)) { v.isChecked = true; return@setOnCheckedChangeListener }
                    if (on) p25Bands += band.key else p25Bands -= band.key
                    Prefs.setP25Bands(this@SettingsActivity, p25Bands.toSet())
                }
            })
        }
        lines("Watch these talkgroups", "1234 Sheriff dispatch\n2001", Prefs.p25Talkgroups(this),
            "P25: alerts when a call starts on one of them, and names them on the P25 talkgroups screen. One per line: the " +
            "talkgroup number, with an optional name. 23* watches every talkgroup starting with 23 (2300, 2301, 2307...), and * every " +
            "talkgroup; a line with the exact number keeps its own name.") { Prefs.setP25Talkgroups(this, it) }
        info(box.label("Talkgroup alerts"), "How P25 alerts reach you: a watched talkgroup's call starting, a radio keying up nearby and " +
            "unusual talkgroup activity. Untick Voice or Sound so they don't talk or beep over P25 voice. Other radio alerts follow " +
            "the Two-way radio category in What to detect.", "Talkgroup alerts")
        box.addView(alertKindChips(Prefs.p25AlertsOff(this), false, "P25 talkgroups") { Prefs.setP25AlertsOff(this, it) })
        slider(0, 60, Prefs.p25LogDays(this), { if (it == 0) "Keep the P25 call log: off" else "Keep the P25 call log: $it days" }) {
            Prefs.setP25LogDays(this, it)
        }
        info(box.getChildAt(box.childCount - 2), "Every call the control channel grants (time, talkgroup, radio, channel) is kept on the " +
            "phone this long, for P25 talkgroups › History and Export: no internet or talkgroup list needed. About 1 MB per busy day. " +
            "0 keeps nothing and deletes the log.", "Keep the P25 call log")
        scan("Alert on unusual talkgroup activity", Prefs.p25Unusual(this),
            "Compares each talkgroup's calls in the last hour with the same hour on the days before, from the call log. Alerts when " +
            "one is at least three times busier than usual, or busy for the first time. Starts after the log has " +
            "${com.rfsentinel.app.sdr.P25History.BASELINE_DAYS} days in it, and needs the call log kept.") { Prefs.setP25Unusual(this, it) }
        scan("Listen for radios keying up nearby", Prefs.p25Inputs(this),
            "When a call starts, the SDR leaves the control channel for a fraction of a second and listens where that call's radio " +
            "transmits. A strong signal there means the radio talking is close to you, not just somewhere the site covers. At most " +
            "once every few seconds; the control channel misses a few messages each time. Also every 20 s it listens 1.5 s where " +
            "radios call the site: a radio switching on, changing talkgroup or sending status or data shows there, nobody talking. " +
            "Uses the radio sweep's sensitivity.") {
            Prefs.setP25Inputs(this, it)
        }
        scan("Record P25 voice calls", Prefs.p25Record(this),
            "For testing P25 voice: when a clear (not encrypted) call starts, the SDR leaves the control channel for " +
            "${com.rfsentinel.app.sdr.P25Record.SECONDS} s and saves that call's radio signal to a file, about 1 MB each. Nothing " +
            "is decoded or played. At most one call every 20 s; the last ${com.rfsentinel.app.sdr.P25Record.KEEP} are kept. " +
            "Share them with the button below. Recording radio calls is not allowed everywhere: check the law where you are.") {
            Prefs.setP25Record(this, it)
        }
        box.addView(com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Share P25 recordings"
            setOnClickListener { shareP25Recordings() }
        })
        box.addView(infoRow(choiceRow("Listen to P25 voice", listOf("Off", "Watched talkgroups", "All clear calls"), Prefs.p25Listen(this)) {
            Prefs.setP25Listen(this, it)
        }, "Experimental. Plays clear (not encrypted) P25 calls as they happen, through the speaker, headphones or car like other audio. " +
            "The SDR leaves the control channel for the call and misses its messages meanwhile: one call at a time, at most " +
            "2 minutes each. With a second SDR plugged in (and Detect TETRA radios off), the second one plays the calls and the first stays on the control channel. Watched talkgroups: only those in Watch these talkgroups. Mute on the P25 talkgroups screen pauses it; Hold there (or tapping a talkgroup) plays only that talkgroup and keeps the SDR on P25 until Release. " +
            "Encrypted calls can't be played. Listening to radio calls is not allowed everywhere, and some places forbid it in " +
            "a vehicle: check the law where you are.", "Listen to P25 voice"))
        val voiceGroup = group("voice", "Saved voice")
        scan("Save played calls", Prefs.p25SaveCalls(this),
            "Keeps the sound of each P25 call played, and of each transmission Play voice transmissions plays (walkie-talkies...), " +
            "on the phone only, to listen to again in Tools › Voice history. The last ${com.rfsentinel.app.sdr.P25Record.CALLS_KEEP} are kept, " +
            "about 1 MB per minute of P25 voice, 4 MB of walkie-talkie voice. " +
            "Recording radio calls is not allowed everywhere: check the law where you are.") {
            Prefs.setP25SaveCalls(this, it); com.rfsentinel.app.sdr.SdrRadio.saveCalls = it
        }
        transcribeBox = scan("Transcribe saved voice", Prefs.p25Transcribe(this),
            "Experimental, Android 13 and newer. Each saved call and transmission (Save played calls, above, and Record voice " +
            "transmissions in Radio sweep) is turned into text by Android's own on-device speech recognition, shown under it in " +
            "Tools › Voice history. Everything stays " +
            "on the phone. Android lets an app use its speech recognition only with the microphone permission, so it asks for " +
            "it: ESMER TRAFFIC never opens the microphone, it gives the recognizer the call's sound. Radio speech is noisy and " +
            "full of codes, so expect mistakes. For other languages, download them for offline speech in Android's settings." +
            (if (com.rfsentinel.app.sdr.WhisperNative.available) " With the Whisper model (button below) Whisper transcribes instead: English only, " +
                "on any Android version, no microphone permission. The model (75 MB) is downloaded from Hugging Face only when you tap " +
                "the button, and stays on the phone." else "")) {
            when {
                !it -> setP25Transcribe(false)
                com.rfsentinel.app.sdr.P25Whisper.ready(this) -> setP25Transcribe(true)
                android.os.Build.VERSION.SDK_INT < 33 && com.rfsentinel.app.sdr.WhisperNative.available -> {
                    Toast.makeText(this, "Download the Whisper model below first", Toast.LENGTH_LONG).show(); transcribeBox?.isChecked = false
                }
                android.os.Build.VERSION.SDK_INT < 33 -> {
                    Toast.makeText(this, "Needs Android 13 or newer", Toast.LENGTH_LONG).show(); transcribeBox?.isChecked = false
                }
                checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED -> setP25Transcribe(true)
                else -> speechPermission.launch(android.Manifest.permission.RECORD_AUDIO)
            }
        }
        if (com.rfsentinel.app.sdr.WhisperNative.available) box.addView(whisperButton())
        val pagerGroup = group("pagers", "Pagers")
        pagerFreqField = lines("Pager frequencies", "466.075 Fire dispatch", Prefs.pagerFreqs(this),
            "Leave empty to scan for paging channels. If you know yours, enter it in MHz with an optional name, one per line: the SDR " +
            "listens there and doesn't scan, so a quiet channel isn't missed. With two or more, the Pager messages screen gets a " +
            "button for each, to stay on one.") { Prefs.setPagerFreqs(this, it) }
        box.addView(android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            addView(com.google.android.material.button.MaterialButton(this@SettingsActivity, null,
                android.R.attr.borderlessButtonStyle).apply {
                text = "Import"
                setOnClickListener { pagerImport.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "*/*")) }
            })
            addView(com.google.android.material.button.MaterialButton(this@SettingsActivity, null,
                android.R.attr.borderlessButtonStyle).apply {
                text = "Export"
                setOnClickListener { pagerExport.launch("pager-frequencies.txt") }
            })
        })
        info(box.label("POCSAG speeds"), "Which POCSAG speeds to decode. Fewer use less battery. FLEX is always decoded.", "POCSAG speeds")
        box.addView(com.google.android.material.chip.ChipGroup(this).apply {
            chipSpacingHorizontal = dp(6); chipSpacingVertical = 0
            var now = Prefs.pagerSpeeds(this@SettingsActivity)
            com.rfsentinel.app.sdr.PagerDemod.SPEEDS.forEach { speed ->
                addView(com.rfsentinel.app.ui.FitChip(this@SettingsActivity).apply {
                    text = "$speed"; isCheckable = true
                    com.rfsentinel.app.ui.ChipStyle.apply(this)
                    isChecked = speed in now
                    contentDescription = "POCSAG $speed baud"
                    setOnClickListener {
                        now = if (isChecked) now + speed else now - speed
                        Prefs.setPagerSpeeds(this@SettingsActivity, now)
                    }
                })
            }
        })
        lines("Watch these pagers", "1234567 Station 4\ncardiac arrest", Prefs.pagerWatch(this),
            "Alerts when a page matches. One per line: a capcode, also called a RIC, with an optional name, or words to find in the " +
            "page. A line starting with a number is a capcode. One alert a minute at most for each line.") { Prefs.setPagerWatch(this, it) }
        lines("Ignore these pagers", "1234567", Prefs.pagerIgnore(this),
            "Pages to these capcodes, one per line, are dropped: no list entry, no alert.") { Prefs.setPagerIgnore(this, it) }
        info(box.label("Pager alerts"), "How a watched page reaches you. Untick Sound and Voice for silent alerts.", "Pager alerts")
        box.addView(alertKindChips(Prefs.pagerAlertsOff(this), false, "pager watches") { Prefs.setPagerAlertsOff(this, it) })
        scan("Show page text in alerts", Prefs.pagerAlertText(this),
            "Off: the alert only says a page matched, and you read it in Tools › Pager messages. On: the page's text is also on the " +
            "notification, and in Android Auto when connected. It is still never saved or spoken.") { Prefs.setPagerAlertText(this, it) }
        showSdrOptions = {
            val ticked = listOf(sweepBox, adsbBox, p25Box, pagerBox, tpmsBox).count { it.isChecked }
            turnViews.forEach { (scan, views) -> views.forEach { it.shownIf(ticked > 1 && scan.isChecked) } }
            stayRow.shownIf(ticked > 1)
            sweepGroup.shownIf(sweepBox.isChecked)
            p25Group.shownIf(p25Box.isChecked)
            voiceGroup.shownIf(sweepBox.isChecked || p25Box.isChecked)
            pagerGroup.shownIf(pagerBox.isChecked)
        }
        showSdrOptions()

        group("names", "Frequency names")
        freqListText = box.label("", small = true)
        com.rfsentinel.app.sdr.FreqNames.load(this)
        updateFreqListText()
        box.addView(android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            addView(com.google.android.material.button.MaterialButton(this@SettingsActivity, null,
                android.R.attr.borderlessButtonStyle).apply {
                text = "Import CSV"
                setOnClickListener { freqListPicker.launch(arrayOf("text/*", "application/csv", "application/vnd.ms-excel", "*/*")) }
            })
            addView(com.google.android.material.button.MaterialButton(this@SettingsActivity, null,
                android.R.attr.borderlessButtonStyle).apply {
                text = "Clear list"
                setOnClickListener {
                    val n = com.rfsentinel.app.sdr.FreqNames.importedCount
                    if (n == 0) { Toast.makeText(this@SettingsActivity, "No list imported", Toast.LENGTH_SHORT).show(); return@setOnClickListener }
                    // Can't be undone: the imported file is gone, so ask first, as Forget saved places does.
                    MaterialAlertDialogBuilder(this@SettingsActivity)
                        .setTitle("Clear the frequency list?")
                        .setMessage("Removes the $n imported frequency names from this phone. Watched frequencies stay.")
                        .setPositiveButton("Clear") { _, _ -> com.rfsentinel.app.sdr.FreqNames.clearImported(this@SettingsActivity); updateFreqListText() }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            })
        })
        // Its own row: three buttons side by side would be cut off on a narrow screen.
        box.addView(com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Watch this list"
            setOnClickListener {
                val names = com.rfsentinel.app.sdr.FreqNames.importedNames
                val (merged, added, left) = com.rfsentinel.app.sdr.RadioSettings.addTargets(watched.text.toString(), names)
                if (added > 0) watched.setText(merged)
                Toast.makeText(this@SettingsActivity, when {
                    names.isEmpty() -> "Import a frequency list first"
                    left > 0 -> "$added added, $left did not fit: the limit is ${com.rfsentinel.app.sdr.RadioSettings.MAX_TARGETS} watched frequencies"
                    else -> "$added added to Watch these frequencies"
                }, Toast.LENGTH_LONG).show()
            }
        }, android.widget.LinearLayout.LayoutParams(android.view.ViewGroup.LayoutParams.WRAP_CONTENT, android.view.ViewGroup.LayoutParams.WRAP_CONTENT))

        group("radioreference", "RadioReference")
        val rrSwitch = box.toggle("Name hits from RadioReference", Prefs.radioReferenceOn(this),
            "Names a hit from RadioReference's database. Needs your own RadioReference Premium login" +
                (if (com.rfsentinel.app.sdr.RadioReference.builtInKey.isEmpty()) " and developer key" else "") + ", stored encrypted on this phone.") {
            Prefs.setRadioReferenceOn(this, it)
        }
        fun secret(title: String, key: String, password: Boolean) {
            // A label that stays above the field: a hint disappears once something is typed.
            val label = box.label(title)
            box.addView(android.widget.EditText(this).apply {
                id = View.generateViewId(); label.labelFor = id
                setText(com.rfsentinel.app.util.SecureStore.get(this@SettingsActivity, key).orEmpty())
                isSingleLine = true
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    (if (password) android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD else android.text.InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
                androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
                setOnFocusChangeListener { v, has ->
                    if (!has) com.rfsentinel.app.util.SecureStore.put(this@SettingsActivity, key, (v as android.widget.EditText).text.toString().trim())
                }
                secretFields += this to key
            })
        }
        secret("Username, not your email", com.rfsentinel.app.sdr.RadioReference.USER_KEY, false)
        secret("Password", com.rfsentinel.app.sdr.RadioReference.PASS_KEY, true)
        val builtInRrKey = com.rfsentinel.app.sdr.RadioReference.builtInKey.isNotEmpty()
        secret(if (builtInRrKey) "Your own developer key, optional" else "Developer key", com.rfsentinel.app.sdr.RadioReference.APPKEY_KEY, true)
        val rrStatus = box.label(com.rfsentinel.app.sdr.RadioReference.status.ifEmpty { "Stored encrypted on this phone." }, small = true)
        box.addView(com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Test login"
            setOnClickListener {
                saveSecrets()
                rrStatus.text = "Checking…"
                lifecycleScope.launch { rrStatus.text = com.rfsentinel.app.sdr.RadioReference.test(this@SettingsActivity) }
            }
        })
        rrSwitch.isChecked = Prefs.radioReferenceOn(this)

        group("connection", "Connection")
        val networkLabel = box.label("Network SDR")
        info(networkLabel, "Uses an RTL-SDR on another device over WiFi, such as an ESP32 board or a computer running " +
            "rtl_tcp. Enter its address and port; the port is ${com.rfsentinel.app.sdr.RtlTcp.DEFAULT_PORT} if left out. A plugged-in " +
            "USB SDR is used first. Streaming takes about 5 MB/s of WiFi.", "Network SDR")
        box.addView(android.widget.EditText(this).apply {
            id = View.generateViewId(); networkLabel.labelFor = id
            setText(Prefs.networkSdr(this@SettingsActivity)); hint = "192.168.4.1:1234"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    Prefs.setNetworkSdr(this@SettingsActivity, s?.toString().orEmpty().trim())
                    com.rfsentinel.app.sdr.SdrRadio.networkChanged()
                }
            })
        })
        box.toggle("Log everything the RTL-SDR hears", Prefs.sdrLogAll(this),
            "The SDR log also names what it hears: the frequencies found in each sweep and scan, P25 control channels and " +
            "calls, aircraft addresses and callsigns, and each page's capcode and length. Page text is never logged. " +
            "Frequencies can tell where you are, so read the log before you share it. The log keeps about the last 2 MB, " +
            "roughly half an hour with this on. Off, it keeps counts and levels only. With this on, each transmission and P25 " +
            "call the SDR follows is also saved as raw I/Q, to decode again in SDR++, SDRTrunk or dsd-fme: a WAV with the " +
            "channel at 0 Hz, about 48 kHz, I left and Q right, at most ${com.rfsentinel.app.sdr.P25Record.RAW_MAX_S} s each " +
            "(about 6 MB); the last ${com.rfsentinel.app.sdr.P25Record.RAW_KEEP} are kept. Each file is named with its frequency.") { Prefs.setSdrLogAll(this, it) }
        box.addView(com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Share raw SDR captures"
            setOnClickListener { shareRawSdr() }
        })
        box.toggle("Bias-tee power", Prefs.sdrBiasTee(this),
            "Sends power up the antenna cable for an active antenna or an amplifier. Works on RTL-SDR Blog V3 and V4 dongles, " +
            "the HackRF, and a network SDR whose rtl_tcp supports it. Use it only with an antenna or amplifier made for it: an " +
            "antenna that shorts the cable to ground can damage the SDR. The power goes off when scanning stops.") {
            Prefs.setSdrBiasTee(this, it); com.rfsentinel.app.sdr.SdrRadio.deviceSettingsChanged()
        }
        box.toggle("Correct the frequency automatically", Prefs.sdrPpmAuto(this),
            "Learns how far off the SDR's crystal is from a P25 control channel, which broadcasts its own exact frequency, and " +
            "corrects every frequency after that. Cheap dongles can be 20 to 50 ppm off, more than a whole radio channel at " +
            "800 MHz; RTL-SDR Blog dongles are within about 1 ppm. Needs the P25 scan ticked and a P25 system in range. " +
            "Each SDR learns its own; after a correction the radio sweep learns the bands again.") {
            Prefs.setSdrPpmAuto(this, it); com.rfsentinel.app.sdr.SdrRadio.deviceSettingsChanged()
        }
        val ppmLabel = box.label("Frequency correction, ppm")
        info(ppmLabel, "The SDR's crystal error in parts per million, taken out of every frequency. Learned automatically when " +
            "that is on, or type it here, from another SDR app's calibration for example. Leave it at 0 if you don't know.",
            "Frequency correction")
        box.addView(android.widget.EditText(this).apply {
            id = View.generateViewId(); ppmLabel.labelFor = id
            val now = Prefs.sdrPpmShown(this@SettingsActivity)
            setText(if (now == 0f) "" else "%.1f".format(java.util.Locale.US, now)); hint = "0"
            isSingleLine = true
            keyListener = android.text.method.DigitsKeyListener.getInstance("0123456789.,-")
            setRawInputType(android.text.InputType.TYPE_CLASS_NUMBER or android.text.InputType.TYPE_NUMBER_FLAG_DECIMAL or android.text.InputType.TYPE_NUMBER_FLAG_SIGNED)
            androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: android.text.Editable?) {
                    val t = s?.toString().orEmpty().trim().replace(',', '.')
                    // Half-typed ("-", "1.") or out of range: keep the last good value.
                    val v = if (t.isEmpty()) 0f else t.toFloatOrNull()?.takeIf { kotlin.math.abs(it) <= com.rfsentinel.app.sdr.FreqCorrection.MAX_PPM } ?: return
                    if (v == Prefs.sdrPpmShown(this@SettingsActivity)) return
                    Prefs.setSdrPpm(this@SettingsActivity, v, "")
                    com.rfsentinel.app.sdr.SdrRadio.deviceSettingsChanged(afterTyping = true)
                }
            })
        })
    }

    /** The RadioReference fields, saved (encrypted) when they lose focus and when leaving Settings. */
    private val secretFields = mutableListOf<Pair<android.widget.EditText, String>>()

    private fun saveSecrets() {
        for ((field, key) in secretFields) com.rfsentinel.app.util.SecureStore.put(this, key, field.text.toString().trim())
    }

    /** Settings > Navigation: directions, route preferences, distance units and the places kept for it. */
    private fun setupNavSection() {
        val box = binding.sectionNav

        box.toggle("Spoken directions", Prefs.navVoice(this), "Turn-by-turn directions spoken aloud. Muting them never mutes the detection alerts.") { Prefs.setNavVoice(this, it) }
        box.toggle("Scan when a route starts", Prefs.navStartScan(this),
            "Starts scanning when you start a destination. A scan already running is left alone, and the scan keeps going after you arrive.") { Prefs.setNavStartScan(this, it) }
        box.toggle("Keep the screen on while guiding", Prefs.navKeepScreenOn(this)) { Prefs.setNavKeepScreenOn(this, it) }
        box.toggle("Night map after sunset", Prefs.navAutoNight(this),
            "While guiding, the map turns dark after sunset, worked out on the phone from your position and the time. " +
            "Pressing the sun / moon button on the map keeps the look you chose instead.") { Prefs.setNavAutoNight(this, it) }
        box.addView(infoRow(box.label("Routes avoid").also { box.removeView(it) },
            "Ticking one while you plan a route is remembered here for the next one.\n\n" +
            "Speed cameras and plate readers: routes go round the cameras of the camera map (Known cameras) where there is a way round, " +
            "and each route says what is left on it. The cameras along the route are fetched first if they are not on the phone. " +
            "A camera right at the start or end, or on the only bridge, can't be avoided. A detour can be longer."))
        box.toggle("Tolls", Prefs.navAvoidTolls(this)) { Prefs.setNavAvoidTolls(this, it) }
        box.toggle("Highways", Prefs.navAvoidHighways(this)) { Prefs.setNavAvoidHighways(this, it) }
        box.toggle("Ferries", Prefs.navAvoidFerries(this)) { Prefs.setNavAvoidFerries(this, it) }
        box.toggle("Speed cameras", Prefs.navAvoidSpeedCameras(this)) { Prefs.setNavAvoidSpeedCameras(this, it) }
        box.toggle("Plate readers", Prefs.navAvoidPlateReaders(this)) { Prefs.setNavAvoidPlateReaders(this, it) }

        box.label("Places")
        val places = android.widget.TextView(this).apply { textSize = 14f; alpha = 0.8f }
        fun showPlaces() {
            places.text = "Home: ${Prefs.navHome(this@SettingsActivity)?.name ?: "not set"}\n" +
                "Work: ${Prefs.navWork(this@SettingsActivity)?.name ?: "not set"}\n" +
                "${Prefs.navFavorites(this@SettingsActivity).size} starred · ${Prefs.recentDestinations(this@SettingsActivity).size} recent"
        }
        showPlaces()
        box.addView(places)
        box.addView(com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            text = "Forget saved and recent places"
            setOnClickListener {
                MaterialAlertDialogBuilder(this@SettingsActivity)
                    .setTitle("Forget your places?")
                    .setMessage("Removes Home, Work, starred and recent destinations from this phone.")
                    .setPositiveButton("Forget") { _, _ ->
                        Prefs.clearNavPlaces(this@SettingsActivity); Prefs.clearRecentDestinations(this@SettingsActivity); showPlaces()
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        })
    }

    /** Settings > General > Units: metric or imperial for the whole app ([com.rfsentinel.app.util.Units]). */
    private fun setupUnits() {
        val box = binding.sectionGeneral
        val title = android.widget.TextView(this).apply {
            text = "Units"; textSize = 14f
            setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, (2 * resources.displayMetrics.density).toInt())
        }
        box.addView(infoRow(title, "Metric or imperial everywhere in the app: navigation " +
            "distances and the speedometer, the map's scale, cameras, Waze reports, aircraft, and the car screens. " +
            "Automatic uses imperial where the phone's region drives in miles (US, UK...) and metric elsewhere. Imperial shows " +
            "feet, then miles past 1000 ft. Posted speed limits are shown as signed."))
        val group = android.widget.RadioGroup(this)
        for ((key, text) in listOf("auto" to "Automatic", "m" to "Metric · m, km", "ft" to "Imperial · ft, mi")) {
            group.addView(android.widget.RadioButton(this).apply {
                id = View.generateViewId(); this.text = text; tag = key
                isChecked = Prefs.units(this@SettingsActivity) == key
                minHeight = (48 * resources.displayMetrics.density).toInt() // the same row height as the other choices
            })
        }
        group.setOnCheckedChangeListener { g, id ->
            g.findViewById<View>(id)?.tag?.let { Prefs.setUnits(this, it as String); com.rfsentinel.app.util.Units.apply(this) }
        }
        box.addView(group)
    }

    /** Alerts > Snooze length, under Vibration: how long the toolbar speaker, a notification's Mute and the car's snooze last. */
    private fun setupSnoozeLength() {
        val section = binding.sectionAlerts
        val at = (0 until section.childCount).firstOrNull { i ->
            val v = section.getChildAt(i)
            v === binding.vibrateSwitch || (v as? android.view.ViewGroup)?.indexOfChild(binding.vibrateSwitch)?.let { it >= 0 } == true
        } ?: return
        val choices = Prefs.SNOOZE_CHOICES
        val row = choiceRow("Snooze length", choices.map { "$it min" }, choices.indexOf(Prefs.snoozeMinutes(this))) {
            Prefs.setSnoozeMinutes(this, choices[it])
        }
        section.addView(infoRow(row, "How long a snooze silences the alert sound and voice, like a radar detector's mute: the " +
            "speaker button at the top of the main screen (tap it), Mute on an alert notification, and the car's snooze. " +
            "Alerts still show on screen while snoozed. Long-press the speaker button for other lengths or " +
            "to mute until you turn the sound back on.", "Snooze length"), at + 1)
    }

    /** A setting's label with a drop-down of [items] on its right (Snooze length); [onPick] gets the index. */
    private fun choiceRow(label: String, items: List<String>, selected: Int, onPick: (Int) -> Unit): View {
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = (48 * resources.displayMetrics.density).toInt()
        }
        row.addView(android.widget.TextView(this).apply {
            text = label
            setTextAppearance(android.R.style.TextAppearance_Material_Body1)
        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        row.addView(androidx.appcompat.widget.AppCompatSpinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_item, items).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(selected.coerceAtLeast(0))
            contentDescription = label
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) = onPick(position)
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
        // Long choices (an adapter's full name): at most half the row. Sized to its longest choice, the spinner squeezed
        // the label to nothing, one letter per line, and the row grew tall and blank.
        }, if (items.any { it.length > 16 }) android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            else android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        return row
    }

    /** Map > Re-center after, under Auto-recenter: how long after your last touch the map goes back to you. */
    private var recenterDelay: android.widget.Spinner? = null

    private fun setupRecenterDelay() {
        // Under the Auto-recenter row (with its ⓘ).
        val switchRow = binding.mapAutoRecenterSwitch.parent as? android.view.ViewGroup ?: return
        val section = switchRow.parent as? android.view.ViewGroup ?: return
        val choices = Prefs.RECENTER_CHOICES
        val row = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = (48 * resources.displayMetrics.density).toInt()
        }
        row.addView(android.widget.TextView(this).apply {
            text = "Re-center after"
            setTextAppearance(android.R.style.TextAppearance_Material_Body1)
        }, android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
        recenterDelay = androidx.appcompat.widget.AppCompatSpinner(this).apply {
            adapter = android.widget.ArrayAdapter(this@SettingsActivity, android.R.layout.simple_spinner_item,
                choices.map { if (it < 60) "$it s" else "${it / 60} min" }).also {
                it.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
            }
            setSelection(choices.indexOf(Prefs.mapRecenterSec(this@SettingsActivity)).coerceAtLeast(0))
            isEnabled = binding.mapAutoRecenterSwitch.isChecked
            contentDescription = "Re-center after"
            onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
                override fun onItemSelected(parent: android.widget.AdapterView<*>?, view: View?, position: Int, id: Long) {
                    Prefs.setMapRecenterSec(this@SettingsActivity, choices[position])
                }
                override fun onNothingSelected(parent: android.widget.AdapterView<*>?) {}
            }
        }
        row.addView(recenterDelay)
        section.addView(infoRow(row, "After you pan or zoom the map while driving, it goes back to following you once you " +
            "haven't touched it for this long. Turn Auto-recenter off to leave it where you put it.", "Re-center after"),
            section.indexOfChild(switchRow) + 1)
    }

    /** Settings > Map: what the map shows (moved here from the map's menu). Saved as you switch. */
    private fun setupMapSection() {
        setupMapProvider()
        setupMapZoom()
        setupMapTilt()
        setupMapFps()
        binding.map3dBuildingsSwitch.isChecked = Prefs.map3dBuildings(this)
        binding.map3dBuildingsSwitch.setOnCheckedChangeListener { _, on -> Prefs.setMap3dBuildings(this, on) }
        binding.mapMarkerButton.text = com.rfsentinel.app.ui.MarkerPicker.summary(this) + "  ▾"
        binding.mapMarkerButton.setOnClickListener {
            com.rfsentinel.app.ui.MarkerPicker.show(this) { binding.mapMarkerButton.text = com.rfsentinel.app.ui.MarkerPicker.summary(this) + "  ▾" }
        }
        binding.mapKnownCamerasSwitch.isChecked = Prefs.showKnownAlpr(this)
        binding.mapKnownCamerasSwitch.setOnCheckedChangeListener { _, on -> Prefs.setShowKnownAlpr(this, on) }
        setupMapRipples()
        binding.mapAutoRecenterSwitch.isChecked = Prefs.mapAutoRecenter(this)
        binding.mapAutoRecenterSwitch.setOnCheckedChangeListener { _, on -> Prefs.setMapAutoRecenter(this, on); recenterDelay?.isEnabled = on }
        binding.mapSpeedometerSwitch.isChecked = Prefs.mapSpeedometer(this)
        binding.mapSpeedLimitLiveSwitch.isChecked = Prefs.mapSpeedLimitLive(this)
        binding.mapSpeedLimitLiveSwitch.isEnabled = binding.mapSpeedometerSwitch.isChecked
        binding.mapSpeedometerSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setMapSpeedometer(this, on); binding.mapSpeedLimitLiveSwitch.isEnabled = on
        }
        binding.mapSpeedLimitLiveSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setMapSpeedLimitLive(this, on)
            if (!on) com.rfsentinel.app.nav.SpeedLimits.Live.reset()
        }
        binding.mapTowersSwitch.bindLive(Prefs.showCellTowers(this)) { Prefs.setShowCellTowers(this, it) }
        if (!Prefs.CELL_NETWORK) binding.mapTowersSwitch.visibility = View.GONE
        binding.mapCctvSwitch.isChecked = Prefs.showCctv(this)
        binding.mapCctvPrivateSwitch.isChecked = Prefs.cctvPrivate(this)
        binding.mapCctvPrivateSwitch.isEnabled = binding.mapCctvSwitch.isChecked
        binding.mapCctvSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setShowCctv(this, on)
            binding.mapCctvPrivateSwitch.isEnabled = on
        }
        binding.mapCctvPrivateSwitch.setOnCheckedChangeListener { _, on -> Prefs.setCctvPrivate(this, on) }
        binding.mapDeleteCamerasButton.setOnClickListener {
            MaterialAlertDialogBuilder(this)
                .setTitle("Delete downloaded cameras?")
                .setMessage("Removes the saved plate, speed, red-light and CCTV cameras. They download again as you use the map.")
                .setPositiveButton("Delete") { _, _ ->
                    // Stop a running download first, or it would put cameras back afterwards.
                    com.rfsentinel.app.alpr.DeflockBulk.cancel()
                    com.rfsentinel.app.alpr.AlprStore.clear(this)
                    com.rfsentinel.app.alpr.CctvStore.clear(this)
                    // A running scan drops the deleted cameras from its warnings too.
                    if (com.rfsentinel.app.service.ScanForegroundService.isRunning) runCatching {
                        startService(Intent(this, com.rfsentinel.app.service.ScanForegroundService::class.java)
                            .setAction(com.rfsentinel.app.service.ScanForegroundService.ACTION_REFRESH_LOCATION))
                    }
                    Toast.makeText(this, "Downloaded cameras deleted", Toast.LENGTH_SHORT).show()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** Settings > Map > 3D view angle: how far the driving view leans back (flatter = more overhead, steeper = further down the road). */
    private fun setupMapTilt() {
        binding.map3dTiltSlider.setLabelFormatter { "${it.toInt()}°" }
        binding.map3dTiltSlider.addOnChangeListener { _, v, fromUser ->
            if (!fromUser) return@addOnChangeListener
            Prefs.setMap3dTilt(this, v.toDouble()); showMapTilt(v.toDouble())
        }
        refreshMapTilt()
    }

    /**
     * Settings › Passed alerts log, just above Data: the on/off switch and how long records are kept. Built here
     * because the screen's layout has no room left for another view id; [setupSections] then folds it like the others.
     */
    private fun buildPassLogSection() {
        val parent = binding.headerData.parent as LinearLayout
        val at = parent.indexOfChild(binding.headerData)
        passLogHeader = TextView(this, null, 0, R.style.SettingsHeader).apply { text = "Passed alerts log" }
        passLogBody = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        parent.addView(passLogHeader, at, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        parent.addView(passLogBody, at + 1, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        val sw = SwitchMaterial(this).apply {
            text = "Log passed alerts"
            bindLive(Prefs.passLog(this@SettingsActivity)) { Prefs.setPassLog(this@SettingsActivity, it) }
        }
        passLogBody.addView(sw)
        info(sw, "Saves a record each time you drive past a speed camera, a red-light camera, a Waze police report or a Waze " +
            "mobile speed camera you were warned about, with the limit and your speed there. Menu › Passed alerts log shows them. " +
            "Kept on this phone only. Needs scanning to be running and the GPS.")
        val choices = Prefs.PASS_LOG_KEEP_CHOICES
        val row = choiceRow("Keep records for", Prefs.PASS_LOG_KEEP_LABELS, choices.indexOf(Prefs.passLogKeepDays(this))) { i ->
            val days = choices.getOrNull(i) ?: return@choiceRow
            if (days != Prefs.passLogKeepDays(this)) {
                Prefs.setPassLogKeepDays(this, days)
                val app = applicationContext
                lifecycleScope.launch { com.rfsentinel.app.data.PassLog.prune(app) }
            }
        }
        passLogBody.addView(infoRow(row, "Records older than this are deleted automatically. Forever keeps them until you " +
            "clear the log.", "Keep records for"))
    }

    /** Settings > Map > Map frame rate, under the 3D view angle: the most frames a second the maps draw. */
    /** Built here, under the map's camera switch: the screen's layout has no room left for another view id. */
    private fun setupMapRipples() {
        val section = binding.sectionMap
        var anchor: View = binding.mapKnownCamerasSwitch
        while (anchor.parent !== section) anchor = anchor.parent as? View ?: return
        val sw = SwitchMaterial(this).apply {
            text = "Alert ripples"
            bindLive(Prefs.mapRipples(this@SettingsActivity)) { Prefs.setMapRipples(this@SettingsActivity, it) }
        }
        section.addView(sw, section.indexOfChild(anchor) + 1)
        info(sw, "Yellow waves around a camera or report ahead that has already warned you, until you pass it, on every " +
            "map (Android Auto too). Off, the icon is still there and the map takes less processor work while you drive.")
    }

    private fun setupMapFps() {
        val slider = binding.map3dTiltSlider
        val section = slider.parent as? android.view.ViewGroup ?: return
        val choices = Prefs.MAP_FPS_CHOICES
        val row = choiceRow("Map frame rate", choices.map { "$it fps" }, choices.indexOf(Prefs.mapMaxFps(this))) {
            Prefs.setMapMaxFps(this, choices[it])
        }
        section.addView(infoRow(row, "The most pictures a second the map draws while it moves. 30 is smooth enough for driving and " +
            "uses about half the processor of 60, which keeps a car screen or a phone cooler. 20 saves more on slow car screens; " +
            "10 saves the most, but the map and your arrow move in visible steps. 60 is the smoothest. Applies the next time the map opens.", "Map frame rate"), section.indexOfChild(slider) + 1)
    }

    /** The slider reaches as far as the chosen map tilts: 60° on OpenFreeMap, 85° on Mapbox. */
    private fun refreshMapTilt() {
        val max = com.rfsentinel.app.ui.MapEngine.chosen(this).maxTilt
        val t = Prefs.map3dTilt(this).coerceAtMost(max)
        binding.map3dTiltSlider.valueTo = max.toFloat()
        binding.map3dTiltSlider.value = (Math.round(t / 5) * 5).toFloat() // the slider crashes on a value off its step
        showMapTilt(t)
    }

    private fun showMapTilt(t: Double) {
        val what = when { t < 15 -> "top-down"; t <= 40 -> "flatter, more overhead"; t <= 55 -> "balanced, like Waze"; else -> "steep: far down the road" }
        binding.map3dTiltText.text = "3D view angle: ${t.toInt()}° · $what"
    }

    /** Settings > Map > Default zoom: how close the map follows you (the "Waze-like" button is the default). */
    private fun setupMapZoom() {
        fun show(z: Double) {
            val what = when {
                z <= 15.25 -> "wide: a neighbourhood"
                z <= 16.25 -> "a few blocks"
                z <= 17.25 -> "street level, close to Waze"
                else -> "very close: the next intersection"
            }
            binding.mapZoomText.text = "Default zoom: ${"%.2f".format(java.util.Locale.US, z).trimEnd('0').trimEnd('.')} · $what"
        }
        val z = Prefs.mapDefaultZoom(this)
        // The slider counts quarter levels (58 = 14.5 ... 74 = 18.5): whole numbers, no rounding errors.
        binding.mapZoomSlider.value = Math.round(z * 4).toFloat(); show(z)
        binding.mapZoomSlider.setLabelFormatter { "%.2f".format(java.util.Locale.US, it / 4.0).trimEnd('0').trimEnd('.') }
        binding.mapZoomSlider.addOnChangeListener { _, v, fromUser ->
            if (!fromUser) return@addOnChangeListener
            Prefs.setMapDefaultZoom(this, v / 4.0); show(v / 4.0)
        }
        binding.mapZoomReset.setOnClickListener {
            Prefs.setMapDefaultZoom(this, Prefs.MAP_ZOOM_WAZE)
            binding.mapZoomSlider.value = (Prefs.MAP_ZOOM_WAZE * 4).toFloat(); show(Prefs.MAP_ZOOM_WAZE)
        }
    }

    /** Settings > Map > Map: OpenFreeMap or Mapbox (the open maps follow it when you're back). */
    private fun setupMapProvider() {
        val btn = binding.mapProviderButton
        fun show() { btn.text = com.rfsentinel.app.ui.MapEngine.chosen(this).label.substringBefore(" (") + "  ▾" }
        show()
        // Built here, not in the XML: the Settings binding is at Java's parameter limit.
        if (com.rfsentinel.app.ui.MapboxSupport.INCLUDED) (btn.parent as android.view.ViewGroup).let { box ->
            box.addView(com.google.android.material.button.MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
                text = "Your Mapbox token"
                setOnClickListener { editMapboxToken { show(); refreshMapTilt() } }
            }, box.indexOfChild(btn) + 1)
        }
        btn.setOnClickListener {
            val all = com.rfsentinel.app.ui.MapEngine.Provider.entries
            if (!com.rfsentinel.app.ui.MapboxSupport.INCLUDED) {
                Toast.makeText(this, "Mapbox isn't available in this build", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            if (!com.rfsentinel.app.ui.MapEngine.mapboxAvailable(this)) {
                editMapboxToken { show(); refreshMapTilt() }
                return@setOnClickListener
            }
            val current = all.indexOf(com.rfsentinel.app.ui.MapEngine.chosen(this))
            MaterialAlertDialogBuilder(this)
                .setTitle("Map provider")
                .setSingleChoiceItems(all.map { it.label }.toTypedArray(), current) { d, which ->
                    Prefs.setMapProvider(this, all[which].key)
                    show()
                    refreshMapTilt()
                    d.dismiss()
                }
                .setNegativeButton("Cancel", null)
                .show()
        }
    }

    /** Settings › Map › Your Mapbox token: a free public token (pk.…) from account.mapbox.com, kept encrypted on the phone. */
    private fun editMapboxToken(done: () -> Unit) {
        val pad = (20 * resources.displayMetrics.density).toInt()
        val own = com.rfsentinel.app.util.SecureStore.get(this, "mapbox_token").orEmpty()
        val input = android.widget.EditText(this).apply {
            setText(own)
            hint = "pk.…"
            isSingleLine = true
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle("Your Mapbox token")
            .setMessage((if (com.rfsentinel.app.ui.MapEngine.mapboxRefused) "Mapbox refused the map this time. " else "") +
                "Make a free account at account.mapbox.com, copy your default public token, which starts with pk., and paste it here. " +
                "Leave it empty to use the built-in one.")
            .setView(android.widget.FrameLayout(this).apply { setPadding(pad, 0, pad, 0); addView(input) })
            .setPositiveButton("Save") { _, _ ->
                val t = input.text.toString().trim()
                if (t.isNotEmpty() && !t.startsWith("pk.")) {
                    Toast.makeText(this, "That isn't a public token: it starts with pk.", Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                com.rfsentinel.app.ui.MapEngine.setMapboxToken(this, t)
                if (t.isNotEmpty()) Prefs.setMapProvider(this, com.rfsentinel.app.ui.MapEngine.Provider.MAPBOX.key)
                done()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun showNote(view: android.widget.TextView?, text: String) {
        view ?: return
        view.text = text
        view.shownIf(text.isNotBlank())
    }

    private val detectorEffectNames = arrayOf(
        "By strength (1 strong, 2 probable, 3 weak, 4 following)",
        "Effect 1", "Effect 2", "Effect 3", "Effect 4"
    )

    private fun updateDetectorEffectButton() {
        binding.detectorEffectButton.text = "Detector sound effect: " +
            detectorEffectNames[Prefs.detectorEffect(this)].substringBefore(" (")
    }

    /** Pick the radar-detector sound effect; each choice plays as a preview. */
    private fun chooseDetectorEffect() {
        var picked = Prefs.detectorEffect(this)
        MaterialAlertDialogBuilder(this)
            .setTitle("Detector sound effect")
            .setSingleChoiceItems(detectorEffectNames, picked) { _, which ->
                picked = which
                com.rfsentinel.app.util.AlertPlayer.previewEffect(this, which)
            }
            .setPositiveButton("OK") { _, _ ->
                Prefs.setDetectorEffect(this, picked)
                updateDetectorEffectButton()
            }
            .setNegativeButton("Cancel", null)
            .setOnDismissListener { com.rfsentinel.app.util.AlertPlayer.stopPreview() }
            .show()
    }

    /**
     * Under a category's switch: a chip per way it alerts you, on unless you
     * turn it off. Opened by the category's ▾ ([fold]); saved at once.
     */
    private fun addCategoryAlertChips(c: Category, sw: SwitchMaterial, fold: android.widget.TextView) {
        val dp = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), 0, 0, (4 * dp).toInt())
        }
        val own = Prefs.categoryThreshold(this, c)
        val level = choiceRow("Alert from", listOf("Alerts setting", "Weak", "Probable", "Strong only"),
            when { own == null -> 0; own < 50 -> 1; own < 80 -> 2; else -> 3 }) {
            Prefs.setCategoryThreshold(this, c, listOf(null, 0, 50, 80)[it])
        }
        box.addView(level)
        info(level, "How sure a match must be before this category alerts you. \"Alerts setting\" follows Settings › Alerts; " +
            "pick Weak, Probable or Strong only to set this category on its own. Weaker matches are still listed.", "Alert from")
        box.addView(android.widget.TextView(this).apply {
            text = "Alerts you with"
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, resources.getDimension(R.dimen.text_caption))
            setTextColor(com.google.android.material.color.MaterialColors.getColor(this, android.R.attr.textColorSecondary))
        })
        box.addView(alertKindChips(Prefs.categoryAlertsOff(this, c), Prefs.hasRadarTicks(c), "${sw.contentDescription ?: sw.text}") {
            Prefs.setCategoryAlertsOff(this, c, it)
        })
        binding.categoryContainer.addView(box)
        folds[sw] = Fold(sw, fold).also { it.add(box) }
    }

    /** A chip per way of alerting (Beep only with [beep]), ticked when it is on; [save] gets the ones turned off. */
    private fun alertKindChips(off: Set<com.rfsentinel.app.data.AlertKind>, beep: Boolean, what: String,
                               save: (Set<com.rfsentinel.app.data.AlertKind>) -> Unit) =
        com.google.android.material.chip.ChipGroup(this).apply {
            chipSpacingHorizontal = dp(6); chipSpacingVertical = 0
            var now = off
            com.rfsentinel.app.data.AlertKind.entries.forEach { kind ->
                if (kind == com.rfsentinel.app.data.AlertKind.BEEP && !beep) return@forEach
                addView(com.rfsentinel.app.ui.FitChip(this@SettingsActivity).apply {
                    text = kind.label; isCheckable = true
                    com.rfsentinel.app.ui.ChipStyle.apply(this)
                    isChecked = kind !in now
                    contentDescription = "${kind.label} alerts for $what"
                    setOnClickListener {
                        now = if (isChecked) now - kind else now + kind
                        save(now)
                    }
                })
            }
        }

    private val folds = HashMap<SwitchMaterial, Fold>()

    /** A category's ▾ and what it opens: its alert chips, then its own settings (aircraft, Waze). */
    private inner class Fold(val sw: SwitchMaterial, val arrow: android.widget.TextView) {
        private var open = false
        private val panels = mutableListOf<View>()
        init {
            arrow.setOnClickListener { open = !open; show() }
            // Turning on a category that has its own settings opens them.
            sw.onToggle { on -> if (on && panels.size > 1) open = true; show() }
        }
        fun add(panel: View) { panels += panel; show() }
        /** Search only looks at what's shown: while searching, a category's own settings show, folded or not (not its chips). */
        fun searching(on: Boolean) { show(); if (on) panels.drop(1).forEach { it.shownIf(sw.isChecked) } }
        private fun show() {
            panels.forEach { it.shownIf(open && sw.isChecked) }
            arrow.text = if (open) "▴" else "▾"
            // Off: nothing to open, but the slot stays so the switches line up.
            arrow.visibility = if (sw.isChecked) View.VISIBLE else View.INVISIBLE
            arrow.contentDescription = "Options for ${sw.contentDescription ?: sw.text}, ${if (open) "expanded" else "collapsed"}"
        }
    }

    /** Aircraft alert distance (1-20 km), search radius (10-50 km) and the feed status, under the aircraft switch. */
    private fun addAircraftControls(sw: SwitchMaterial) {
        val dp = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), 0, 0, (6 * dp).toInt())
        }
        box.addView(detectRow(SwitchMaterial(this).apply {
            text = "Online aircraft feeds"; isChecked = Prefs.aircraftOnline(this@SettingsActivity)
            setOnCheckedChangeListener { _, v -> Prefs.setAircraftOnline(this@SettingsActivity, v) }
        }, "Asks adsb.fi / adsb.lol for aircraft near a position rounded to about 1 km. Turn off to use only " +
            "the aircraft your RTL-SDR hears itself (Settings › RTL-SDR radio › ADS-B aircraft receiver): nothing leaves the phone."))
        box.addView(detectRow(SwitchMaterial(this).apply {
            text = "Alert for circling aircraft"; isChecked = Prefs.aircraftCircling(this@SettingsActivity)
            setOnCheckedChangeListener { _, v -> Prefs.setAircraftCircling(this@SettingsActivity, v) }
        }, "Police and government aircraft within the alert distance always alert. Turn this on to also hear about any other aircraft " +
            "circling within it (news, training, survey and unlisted police flights orbit too). Off: they're only listed and logged."))
        fun kmSlider(label: String, about: String, km: Int, from: Int, to: Int, step: Int,
                     format: (Int) -> String = { com.rfsentinel.app.util.Units.km(it) }, save: (Int) -> Unit) {
            val text = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
            fun show(v: Int) { text.text = "$label ${format(v)}" }
            show(km)
            box.addView(text)
            box.addView(com.google.android.material.slider.Slider(this).apply {
                valueFrom = from.toFloat(); valueTo = to.toFloat(); stepSize = step.toFloat()
                value = (km - km % step).coerceIn(from, to).toFloat()
                contentDescription = about
                setLabelFormatter { format(it.toInt()) }
                addOnChangeListener { _, v, fromUser ->
                    if (!fromUser) return@addOnChangeListener
                    save(v.toInt())
                    show(v.toInt())
                }
            })
        }
        kmSlider("Alert for aircraft within", "Aircraft alert distance in kilometres", Prefs.aircraftAlertKm(this), 1, 20, 1) {
            Prefs.setAircraftAlertKm(this, it)
        }
        kmSlider("Look for aircraft within", "Aircraft search radius in kilometres", Prefs.aircraftRadiusKm(this), 10, 50, 5) {
            Prefs.setAircraftRadiusKm(this, it)
        }
        kmSlider("Refresh online aircraft every", "Online aircraft refresh in seconds", Prefs.aircraftPollSec(this),
            Prefs.AIRCRAFT_POLL_MIN, Prefs.AIRCRAFT_POLL_MAX, 5, { "$it s" }) { Prefs.setAircraftPollSec(this, it) }
        aircraftStatusText = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
        box.addView(aircraftStatusText)
        showNote(aircraftStatusText, com.rfsentinel.app.online.OnlineWatch.aircraftStatus)
        binding.categoryContainer.addView(box)
        folds[sw]?.add(box)
    }

    /**
     * Waze police reports: off by default, enabled only after the use-at-your-own-risk
     * warning is accepted; the user's OpenWeb Ninja key is kept encrypted (SecureStore).
     */
    private fun addWazeControls(sw: SwitchMaterial) {
        val dp = resources.displayMetrics.density
        val box = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding((24 * dp).toInt(), 0, 0, (8 * dp).toInt())
        }
        box.addView(infoRow(android.widget.TextView(this).apply { text = "Source"; textSize = 12f; alpha = 0.75f },
            "OpenWeb Ninja: your own API key; Waze never sees you. It doesn't offer traffic jams as alerts.\n\n" +
            "Waze direct: free and live, no key. Uses an anonymous Waze account on this phone and sends a position rounded to 1 km to Waze."))
        val ninjaBtn = android.widget.RadioButton(this).apply { id = View.generateViewId(); text = "OpenWeb Ninja" }
        val directBtn = android.widget.RadioButton(this).apply { id = View.generateViewId(); text = "Waze direct" }
        val backendGroup = android.widget.RadioGroup(this).apply { addView(ninjaBtn); addView(directBtn) }
        box.addView(backendGroup)
        // Two independent ranges (both backends): how close a report must be to alert, and how far the map shows them.
        // The alert range steps through fixed distances, from 100 m up.
        val steps = Prefs.WAZE_ALERT_STEPS_M
        val alertText = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
        fun showAlert(m: Int) { alertText.text = "Alert when a report is within ${Prefs.formatRange(m)}" }
        val alertNow = Prefs.wazeAlertM(this)
        showAlert(alertNow)
        box.addView(alertText)
        val fastText = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
        fun showFast(m: Int) { fastText.text = "On highways, alert within ${Prefs.formatRange(m)}" }
        lateinit var fastSlider: Slider
        box.addView(slider(0, steps.lastIndex, steps.indexOf(alertNow).coerceAtLeast(0), description = "Waze alert distance",
            format = { Prefs.formatRange(steps[it]) }) {
            Prefs.setWazeAlertM(this, steps[it])
            showAlert(steps[it])
            // Follows this one until it is set on its own.
            val fast = Prefs.wazeFastAlertM(this)
            fastSlider.value = steps.indexOf(fast).coerceAtLeast(0).toFloat()
            showFast(fast)
        })
        val fastNow = Prefs.wazeFastAlertM(this)
        showFast(fastNow)
        box.addView(infoRow(fastText, "At highway speed a report comes up sooner, so a longer distance gives more warning.", "Highway distance"))
        fastSlider = slider(0, steps.lastIndex, steps.indexOf(fastNow).coerceAtLeast(0), description = "Waze alert distance on highways",
            format = { Prefs.formatRange(steps[it]) }) {
            Prefs.setWazeFastAlertM(this, steps[it])
            showFast(steps[it])
        }
        box.addView(fastSlider)
        val viewText = TextView(this).apply { textSize = 12f; alpha = 0.75f }
        fun showView(km: Int) { viewText.text = "Show reports on the map within ${com.rfsentinel.app.util.Units.km(km)}" }
        showView(Prefs.wazeViewKm(this))
        box.addView(viewText)
        box.addView(slider(1, 20, Prefs.wazeViewKm(this), description = "Waze map view range in kilometres",
            format = { com.rfsentinel.app.util.Units.km(it) }) {
            Prefs.setWazeViewKm(this, it)
            showView(it)
        })
        // How often Waze is asked. Each backend has its own steps; only the chosen backend's slider shows.
        fun intervalBlock(direct: Boolean): android.widget.LinearLayout {
            val steps = if (direct) Prefs.WAZE_DIRECT_INTERVALS_S else Prefs.WAZE_NINJA_INTERVALS_S
            val col = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
            val text = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
            val hint = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
            fun show(sec: Int) {
                text.text = "Check for new reports every ${Prefs.formatInterval(sec)}"
                hint.text = when {
                    !direct -> "OpenWeb Ninja bills every check (about half a cent each on pay-as-you-go, check your plan): ${3600 / sec} an hour at this setting."
                    sec < 60 -> "Fresher reports, but your position goes to Waze more often."
                    sec > 90 -> "Over 90 s Waze ends the session in between, so each check logs in again (more data)."
                    else -> ""
                }
                hint.shownIf(hint.text.isNotEmpty())
            }
            val now = Prefs.wazeIntervalS(this, direct)
            show(now)
            col.addView(text)
            col.addView(slider(0, steps.lastIndex, steps.indexOf(now).coerceAtLeast(0), description = "How often to check Waze",
                format = { Prefs.formatInterval(steps[it]) }) {
                Prefs.setWazeIntervalS(this, direct, steps[it])
                show(steps[it])
            })
            col.addView(hint)
            return col
        }
        val directInterval = intervalBlock(true)
        val ninjaInterval = intervalBlock(false)
        box.addView(directInterval)
        box.addView(ninjaInterval)
        // Behaviour switches: each has a line under it saying what it does.
        box.toggle("Slower when parked, faster on fast roads", Prefs.wazeAdaptive(this),
            "Parked for 90 s: checks run 4 times less often. Over 80 km/h: twice as often (Waze direct only).") { Prefs.setWazeAdaptive(this, it) }
        box.toggle("Only alert for reports ahead of me", Prefs.wazeAheadOnly(this),
            "While you drive, only reports on the road you're on, ahead of you, alert, flash or speak - checked on the map's " +
                "roads, so one on a parallel road, a cross street, an overpass or behind you stays quiet (it stays on the list, " +
                "marked \"not on your way\" unless you hide them below). While you are being guided to a destination the route " +
                "decides: only reports on the part of it still ahead count, round corners too. Where the map can't tell yet, " +
                "reports behind you stay quiet. Parked, or before you've driven off, there is no \"ahead\" yet, so reports " +
                "stay quiet until you move.") { Prefs.setWazeAheadOnly(this, it) }
        box.toggle("Hide reports that aren't on my way", Prefs.wazeHideOffWay(this),
            "With the switch above on, a report behind you, on another street or off your route is left off the list (the map " +
                "still shows it). Off: it stays listed, quiet, marked \"not on your way\".") { Prefs.setWazeHideOffWay(this, it) }
        box.toggle("Call out again as I get closer", Prefs.wazeApproach(this),
            "Speaks at 1 km, 500 m and 200 m when voice alerts are on, or in the car.") { Prefs.setWazeApproach(this, it) }
        // What to watch (ticked) and what an alert of that kind does (the menu beside it).
        box.addView(android.widget.TextView(this).apply { text = "What to alert on, and how loud"; textSize = 12f; alpha = 0.75f })
        val levels = com.rfsentinel.app.online.WazePolice.Level.entries
        for (t in com.rfsentinel.app.online.WazePolice.Type.entries) {
            val row = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
            }
            row.addView(com.google.android.material.checkbox.MaterialCheckBox(this).apply {
                layoutParams = android.widget.LinearLayout.LayoutParams(0, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                text = t.label
                isChecked = t.name in Prefs.wazeTypes(this@SettingsActivity)
                setOnCheckedChangeListener { _, on ->
                    val now = Prefs.wazeTypes(this@SettingsActivity).toMutableSet()
                    if (on) now.add(t.name) else now.remove(t.name)
                    if (now.isEmpty()) { isChecked = true; return@setOnCheckedChangeListener } // keep at least one
                    Prefs.setWazeTypes(this@SettingsActivity, now)
                }
            })
            row.addView(spinner(levels.map { it.label }, Prefs.wazeLevel(this, t).ordinal, "What a ${t.label.lowercase()} alert does") {
                Prefs.setWazeLevel(this, t, levels[it])
            })
            box.addView(row)
        }
        val forgetBtn = android.widget.Button(this).apply {
            text = "Forget Waze account"
            setOnClickListener {
                com.rfsentinel.app.online.wazert.WazeRtFetcher.forgetStoredAccount(this@SettingsActivity)
                android.widget.Toast.makeText(this@SettingsActivity, "Waze account forgotten; a new one is made on the next poll", android.widget.Toast.LENGTH_SHORT).show()
            }
        }
        val directBox = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(forgetBtn)
        }
        box.addView(directBox)
        wazeKeyInput = android.widget.EditText(this).apply {
            hint = "OpenWeb Ninja API key"
            isSingleLine = true
            androidx.core.view.ViewCompat.setImportantForAutofill(this, View.IMPORTANT_FOR_AUTOFILL_NO)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
            setText(com.rfsentinel.app.util.SecureStore.get(this@SettingsActivity, com.rfsentinel.app.online.OnlineWatch.WAZE_KEY_NAME).orEmpty())
        }
        box.addView(wazeKeyInput)
        fun showBackend(direct: Boolean) {
            wazeKeyInput?.shownIf(!direct)
            directInterval.shownIf(direct)
            ninjaInterval.shownIf(!direct)
            directBox.shownIf(direct)
        }
        val directNow = Prefs.wazeBackend(this) == Prefs.WAZE_DIRECT
        backendGroup.check(if (directNow) directBtn.id else ninjaBtn.id)
        showBackend(directNow)
        backendGroup.setOnCheckedChangeListener { _, id ->
            if (id == directBtn.id) {
                if (Prefs.wazeDirectAccepted(this)) { Prefs.setWazeBackend(this, Prefs.WAZE_DIRECT); showBackend(true) }
                else {
                    backendGroup.check(ninjaBtn.id)
                    MaterialAlertDialogBuilder(this)
                        .setTitle("Waze direct: use at your own risk")
                        .setMessage(WAZE_DIRECT_WARNING)
                        .setPositiveButton("I understand, use direct") { _, _ ->
                            Prefs.setWazeDirectAccepted(this, true)
                            Prefs.setWazeBackend(this, Prefs.WAZE_DIRECT)
                            backendGroup.check(directBtn.id)
                        }
                        .setNegativeButton("Cancel", null)
                        .show()
                }
            } else { Prefs.setWazeBackend(this, Prefs.WAZE_NINJA); showBackend(false) }
        }
        wazeStatusText = android.widget.TextView(this).apply { textSize = 12f; alpha = 0.75f }
        box.addView(wazeStatusText)
        showNote(wazeStatusText, com.rfsentinel.app.online.OnlineWatch.wazeStatus)
        box.addView(android.widget.Button(this).apply {
            text = "Waze status"
            setOnClickListener { com.rfsentinel.app.ui.WazeUi.openStatus(this@SettingsActivity) }
        })
        binding.categoryContainer.addView(box)
        folds[sw]?.add(box)
        sw.onToggle { on ->
            if (on && !Prefs.wazeReady(this)) {
                sw.isChecked = false
                val direct = Prefs.wazeBackend(this) == Prefs.WAZE_DIRECT
                MaterialAlertDialogBuilder(this)
                    .setTitle("Waze reports: use at your own risk")
                    .setMessage(if (direct) WAZE_DIRECT_WARNING else WAZE_WARNING)
                    .setPositiveButton("I understand, enable") { _, _ ->
                        Prefs.setWazeAccepted(this, true)
                        if (direct) Prefs.setWazeDirectAccepted(this, true)
                        sw.isChecked = true
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
    }

    private fun updateBannerButtons() {
        binding.bannerClearButton.isEnabled = ThemeManager.hasGlobalBanner(this)
    }

    /** The built-in themes, then your own (long-press one to edit it), then the buttons to make or import one. */
    private fun buildThemeList() {
        binding.themeGroup.removeAllViews()
        val current = ThemeManager.current(this)
        val custom = ThemeManager.custom(this)
        fun choice(title: String, checked: Boolean, selected: () -> Boolean, choose: () -> Unit) = RadioButton(this).apply {
            id = View.generateViewId()
            text = title
            isChecked = checked
            setOnCheckedChangeListener { _, checked ->
                if (checked && !selected()) {
                    resumeScroll = binding.root.scrollY
                    choose()
                    recreate()
                }
            }
        }.also { binding.themeGroup.addView(it) }
        ThemeManager.builtIn.forEach { theme ->
            choice(theme.title, theme == current, { theme == ThemeManager.current(this) }) { ThemeManager.set(this, theme) }
        }
        CustomThemes.all(this).forEach { theme ->
            choice(theme.name, current == ThemeManager.AppTheme.CUSTOM && custom?.id == theme.id,
                { ThemeManager.current(this) == ThemeManager.AppTheme.CUSTOM && ThemeManager.custom(this)?.id == theme.id }) {
                ThemeManager.setCustom(this, theme.id)
            }.setOnLongClickListener { editTheme(theme.id); true }
        }
    }

    private fun editTheme(id: String?) {
        startActivity(Intent(this, com.rfsentinel.app.ui.ThemeMakerActivity::class.java).apply { if (id != null) putExtra(com.rfsentinel.app.ui.ThemeMakerActivity.EXTRA_ID, id) })
    }

    private val themeFilePicker = registerForActivityResult(androidx.activity.result.contract.ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        ThemeImport.open(this, uri) { resumeScroll = binding.root.scrollY; recreate() }
    }

    private fun setupThemeButtons() {
        val box = binding.sectionAppearance
        val at = box.indexOfChild(binding.themeGroup) + 1
        val row = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL }
        fun btn(text: String, onClick: () -> Unit) = com.google.android.material.button.MaterialButton(this, null, com.google.android.material.R.attr.materialButtonOutlinedStyle).apply {
            this.text = text; setOnClickListener { onClick() }
        }.also { row.addView(it, android.widget.LinearLayout.LayoutParams(-1, -2)) }
        // The themes' descriptions, in the ⓘ of a "Theme" label above the list.
        val themesInfo = ThemeManager.builtIn.joinToString("\n\n") { t ->
            t.title + ": " + t.description +
                if (t == ThemeManager.AppTheme.MATERIAL_YOU && !ThemeManager.isDynamicColorAvailable) " (this phone: standard Material 3 colours)" else ""
        } + "\n\nYour own themes are listed after these: long-press one to edit it."
        box.addView(infoRow(android.widget.TextView(this).apply {
            text = "Theme"; setPadding(0, (10 * resources.displayMetrics.density).toInt(), 0, 0); textSize = 14f
        }, themesInfo), at - 1)
        btn("Create a custom theme...") { editTheme(null) }
        btn("Edit a theme...") {
            val all = CustomThemes.all(this)
            if (all.isEmpty()) Toast.makeText(this, "You have no custom themes yet", Toast.LENGTH_SHORT).show()
            else MaterialAlertDialogBuilder(this).setTitle("Edit which theme?")
                .setItems(all.map { it.name }.toTypedArray()) { _, i -> editTheme(all[i].id) }.show()
        }
        btn("Import a theme file...") { themeFilePicker.launch(arrayOf("application/json", "text/plain", "*/*")) }
        info(row.getChildAt(0), "Make your own theme: colours, font, banner, header and map marker. Export it as a file to share it.")
        box.addView(row, at + 1)
        setupScreenStyle()
    }

    /** Per screen: the visual style (gauges, bars, charts) or the plain list it had before. */
    private fun setupScreenStyle() {
        val box = binding.sectionAppearance
        val dp = resources.displayMetrics.density
        box.addView(infoRow(android.widget.TextView(this).apply {
            text = "Screen style"; setPadding(0, (14 * dp).toInt(), 0, 0); textSize = 14f
        }, "On: the screen shows gauges, signal bars and charts.\n\nOff: the plain text list it had before.\n\n" +
            "Each of these screens also has a list / visual button at the top to switch it there."))
        com.rfsentinel.app.ui.VisualMode.Screen.values().forEach { s ->
            box.addView(SwitchMaterial(this).apply {
                text = s.label
                isChecked = com.rfsentinel.app.ui.VisualMode.on(this@SettingsActivity, s)
                setOnCheckedChangeListener { _, on -> com.rfsentinel.app.ui.VisualMode.set(this@SettingsActivity, s, on) }
            }, android.widget.LinearLayout.LayoutParams(-1, -2))
        }
    }

    override fun onDestroy() {
        stopObservingPrefetch?.invoke()
        stopObservingDeflock?.invoke()
        super.onDestroy()
    }

    /** True once the screen shows the saved values, so leaving it can save them back. */
    private var loaded = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySettingsBinding.inflate(layoutInflater)
        // The search field stays pinned above the scrolling settings.
        val page = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            // The page holds focus, so opening Settings doesn't pop the keyboard up.
            isFocusableInTouchMode = true
            addView(searchBar())
            addView(binding.root, android.widget.LinearLayout.LayoutParams(android.widget.LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f))
        }
        setContentView(page)
        page.applySystemBarInsets()
        page.requestFocus()
        title = "Settings"
        supportActionBar?.setDisplayHomeAsUpEnabled(true)

        // Appearance: applied immediately (the screen restyles itself).
        buildThemeList()
        setupThemeButtons()

        resumeScroll?.let { y ->
            binding.root.post {
                if (isFinishing || isDestroyed) return@post
                binding.root.scrollTo(0, y)
                resumeScroll = null
            }
        }

        binding.runSetupButton.setOnClickListener {
            startActivity(android.content.Intent(this, com.rfsentinel.app.ui.SetupActivity::class.java))
            finish()
        }
        binding.bannerPickButton.setOnClickListener { bannerPicker.launch("image/*") }
        binding.bannerClearButton.setOnClickListener {
            ThemeManager.clearBanner(this)
            updateBannerButtons()
            Toast.makeText(this, "Banner removed", Toast.LENGTH_SHORT).show()
        }
        updateBannerButtons()
        buildPassLogSection()
        setupSections()

        binding.disable2gButton.setOnClickListener {
            val opened = runCatching { startActivity(Intent(Settings.ACTION_NETWORK_OPERATOR_SETTINGS)) }.isSuccess ||
                runCatching { startActivity(Intent(Settings.ACTION_WIRELESS_SETTINGS)) }.isSuccess
            Toast.makeText(
                this,
                if (opened) "Look for \"Allow 2G\" and turn it off (on some phones: SIMs > your SIM)"
                else "Open Settings > Network > SIMs and turn off \"Allow 2G\"",
                Toast.LENGTH_LONG
            ).show()
        }
        binding.cellSecurityButton.setOnClickListener {
            // The Cellular security page (Android 15+); else the general security page.
            val opened = runCatching { startActivity(Intent("android.settings.CELLULAR_NETWORK_SECURITY")) }.isSuccess ||
                runCatching { startActivity(Intent(Settings.ACTION_SECURITY_SETTINGS)) }.isSuccess
            Toast.makeText(
                this,
                if (opened) "Look for Cellular security > Network notifications (Android 15+ only)"
                else "Open Settings > Security & privacy > More security & privacy > Cellular security",
                Toast.LENGTH_LONG
            ).show()
        }
        binding.bootSwitch.isChecked = Prefs.autoStartOnBoot(this)
        binding.openStartSwitch.isChecked = Prefs.autoStartOnOpen(this)
        binding.carAutoSwitch.isChecked = Prefs.carAutoStart(this)

        // Categories
        for (c in Category.entries) {
            if (c == Category.CELL_ANOMALY && !Prefs.CELL_NETWORK) continue
            if (c == Category.RADIO && !Prefs.SDR) continue
            if (c == Category.AIRCRAFT && !Prefs.AIRCRAFT) continue
            val (short, more) = splitTitle(c.title)
            val sw = SwitchMaterial(this).apply {
                text = short
                isChecked = Prefs.categoryEnabled(this@SettingsActivity, c)
            }
            val details = listOfNotNull(more, if (c == Category.POLICE_REPORT) WAZE_WARNING_SHORT else null).joinToString("\n\n")
            val fold = foldIcon()
            binding.categoryContainer.addView(detectRow(sw, details.ifEmpty { null }, short, fold))
            categorySwitches[c] = sw
            switchWas[sw] = sw.isChecked
            addCategoryAlertChips(c, sw, fold)
            if (c == Category.ALPR) addCameraControls()
            if (c == Category.AIRCRAFT) addAircraftControls(sw)
            if (c == Category.POLICE_REPORT) addWazeControls(sw)
        }
        // Alerts
        val threshold = Prefs.alertThreshold(this)
        binding.thresholdGroup.checkIndex(when {
            threshold >= 80 -> 2
            threshold >= 50 -> 1
            else -> 0
        })
        binding.soundSwitch.isChecked = Prefs.soundEnabled(this)
        setupAlertSoundStyle()
        binding.alertVolumeGroup.checkIndex(Prefs.alertVolume(this).ordinal)
        // Each choice plays the alert sound at that volume.
        binding.alertVolumeGroup.setOnCheckedChangeListener { g, _ ->
            Prefs.setAlertVolume(this, Prefs.AlertVolume.entries[g.checkedIndex.coerceAtLeast(0)])
            com.rfsentinel.app.util.AlertPlayer.previewEffect(this, Prefs.detectorEffect(this))
        }
        setupAlertLevels()
        binding.vibrateSwitch.isChecked = Prefs.vibrateEnabled(this)
        binding.carMessagesSwitch.isChecked = Prefs.carMessages(this)
        setupSnoozeLength()
        binding.detectorSoundSwitch.isChecked = Prefs.detectorSound(this)
        binding.startupSweepSwitch.isChecked = Prefs.startupSweep(this)
        binding.gpsVoiceSwitch.isChecked = Prefs.gpsVoice(this)
        updateDetectorEffectButton()
        binding.detectorEffectButton.isEnabled = binding.detectorSoundSwitch.isChecked
        binding.detectorSoundSwitch.setOnCheckedChangeListener { _, on -> binding.detectorEffectButton.isEnabled = on }
        binding.detectorEffectButton.setOnClickListener { chooseDetectorEffect() }
        binding.voiceSwitch.isChecked = Prefs.voiceEnabled(this)
        binding.shortVoiceSwitch.isChecked = Prefs.shortVoice(this)
        setupVoiceControls()
        binding.discreetSwitch.isChecked = Prefs.discreetMode(this)
        binding.fullscreenSwitch.isChecked = Prefs.fullscreen(this)
        binding.fullscreenSwitch.setOnCheckedChangeListener { _, on ->
            Prefs.setFullscreen(this, on)
            (application as com.rfsentinel.app.RFSentinelApp).applyFullscreen(this) // right away
        }
        binding.rotationGroup.checkIndex(Prefs.rotation(this).ordinal)
        binding.rotationGroup.setOnCheckedChangeListener { group, _ ->
            Prefs.Rotation.entries.getOrNull(group.checkedIndex)?.let { Prefs.setRotation(this, it) }
            (application as com.rfsentinel.app.RFSentinelApp).applyOrientation(this) // turns right away
        }
        binding.floatingMapSwitch.isChecked = Prefs.floatingMap(this) && Settings.canDrawOverlays(this)
        binding.floatingMapSwitch.setOnCheckedChangeListener { sw, on ->
            if (on && !Settings.canDrawOverlays(this)) {
                sw.isChecked = false
                MaterialAlertDialogBuilder(this)
                    .setTitle("Allow the floating map")
                    .setMessage("Android needs the \"Display over other apps\" permission for the floating map. " +
                        "Turn it on for ESMER TRAFFIC on the next screen, then come back and switch the map on.")
                    .setPositiveButton("Open settings") { _, _ ->
                        runCatching {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }
        binding.bubbleSwitch.isChecked = Prefs.threatBubble(this) && Settings.canDrawOverlays(this)
        val bubbleSizeText = findViewById<android.widget.TextView>(R.id.bubbleSizeText)
        val bubbleSizeSlider = findViewById<com.google.android.material.slider.Slider>(R.id.bubbleSizeSlider)
        fun showBubbleSize(dp: Int) { bubbleSizeText.text = "Bubble size: ${dp * 100 / Prefs.BUBBLE_DP}%" }
        bubbleSizeSlider.value = Prefs.threatBubbleDp(this).toFloat(); showBubbleSize(Prefs.threatBubbleDp(this))
        bubbleSizeSlider.setLabelFormatter { "${it.toInt() * 100 / Prefs.BUBBLE_DP}%" }
        bubbleSizeSlider.addOnChangeListener { _, v, fromUser ->
            if (!fromUser) return@addOnChangeListener
            Prefs.setThreatBubbleDp(this, v.toInt()); showBubbleSize(v.toInt())
            com.rfsentinel.app.ui.ThreatBubble.relayout(this)
        }
        findViewById<android.view.View>(R.id.bubbleResetButton).setOnClickListener {
            com.rfsentinel.app.ui.ThreatBubble.resetPosition(this)
            android.widget.Toast.makeText(this, "Bubble back at the top left", android.widget.Toast.LENGTH_SHORT).show()
        }
        binding.bubbleSwitch.setOnCheckedChangeListener { sw, on ->
            if (on && !Settings.canDrawOverlays(this)) {
                sw.isChecked = false
                MaterialAlertDialogBuilder(this)
                    .setTitle("Allow the floating bubble")
                    .setMessage("Android needs the \"Display over other apps\" permission for the bubble. " +
                        "Turn it on for ESMER TRAFFIC on the next screen, then come back and switch the bubble on.")
                    .setPositiveButton("Open settings") { _, _ ->
                        runCatching {
                            startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:$packageName")))
                        }
                    }
                    .setNegativeButton("Cancel", null)
                    .show()
            }
        }

        updateSdrStatus()
        binding.allLogsButton.setOnClickListener { exportSdrLog() }
        binding.screenModeGroup.checkIndex(Prefs.screenMode(this).ordinal)
        binding.knownAlprSwitch.isChecked = Prefs.knownAlprAlerts(this)
        binding.cellChangeSwitch.isChecked = Prefs.cellChangeAlerts(this)
        binding.speedCameraSwitch.isChecked = Prefs.speedCameraAlerts(this)
        setupOverSpeed()
        binding.autoCamerasSwitch.isChecked = Prefs.autoCameras(this)
        setupMapSection()
        setupNavSection()
        setupUnits()
        if (Prefs.SDR) setupRadioSection()
        addDetails()
        setupRecenterDelay()
        binding.autoUpdateSwitch.isChecked = Prefs.autoUpdateCheck(this)
        binding.prereleaseSwitch.isChecked = Prefs.updatePrereleases(this)
        fun showRadius(km: Int) {
            binding.cameraRadiusText.text = "Download radius: ${com.rfsentinel.app.util.Units.km(km)}"
            binding.prefetchCamerasButton.text = "Download cameras around me"
        }
        Prefs.cameraRadiusKm(this).let { km -> binding.cameraRadiusSlider.value = ((km + 5) / 10 * 10).coerceIn(10, 200).toFloat(); showRadius(km) }
        binding.cameraRadiusSlider.setLabelFormatter { com.rfsentinel.app.util.Units.km(it.toInt()) }
        binding.cameraRadiusSlider.addOnChangeListener { _, value, fromUser ->
            if (!fromUser) return@addOnChangeListener
            Prefs.setCameraRadiusKm(this, value.toInt())
            showRadius(value.toInt())
        }
        binding.prefetchCamerasButton.setOnClickListener { com.rfsentinel.app.alpr.CameraPrefetch.start(this) }
        updateIgnoredCamerasText()
        binding.ignoredCamerasButton.setOnClickListener {
            com.rfsentinel.app.alpr.IgnoredCameras.clear(this)
            updateIgnoredCamerasText()
            Toast.makeText(this, "Every camera alerts again", Toast.LENGTH_SHORT).show()
        }
        stopObservingPrefetch = com.rfsentinel.app.alpr.CameraPrefetch.observe { s ->
            val located = com.rfsentinel.app.alpr.CameraPrefetch.canRun(this)
            binding.prefetchCamerasButton.isEnabled = located &&
                s !is com.rfsentinel.app.alpr.CameraPrefetch.State.Locating && s !is com.rfsentinel.app.alpr.CameraPrefetch.State.Downloading
            binding.prefetchCamerasText.text = com.rfsentinel.app.ui.cameraPrefetchText(s, located)
        }
        // The built-in Australian camera list: how many, from where, and when it was last updated (monthly).
        val builtInCameras = TextView(this).apply {
            setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, binding.prefetchCamerasText.textSize)
            setTextColor(binding.prefetchCamerasText.currentTextColor)
            setPadding(binding.prefetchCamerasText.paddingLeft, 0, binding.prefetchCamerasText.paddingRight, binding.prefetchCamerasText.paddingBottom)
            text = com.rfsentinel.app.alpr.BundledCameras.summary
        }
        (binding.prefetchCamerasText.parent as? android.view.ViewGroup)?.let { p -> p.addView(builtInCameras, p.indexOfChild(binding.prefetchCamerasText) + 1) }
        Thread({
            com.rfsentinel.app.alpr.AlprStore.load(applicationContext)
            runOnUiThread { builtInCameras.text = com.rfsentinel.app.alpr.BundledCameras.summary }
        }, "BuiltInCameras").apply { isDaemon = true }.start()
        binding.deflockButton.setOnClickListener { com.rfsentinel.app.alpr.DeflockBulk.start(this) }
        stopObservingDeflock = com.rfsentinel.app.alpr.DeflockBulk.observe { s ->
            binding.deflockButton.isEnabled = !com.rfsentinel.app.alpr.DeflockBulk.isRunning
            val last = Prefs.deflockUpdated(this)
            binding.deflockText.text = when (s) {
                is com.rfsentinel.app.alpr.DeflockBulk.State.Downloading ->
                    "Downloading · ${s.detail.ifEmpty { "${s.done}/${s.total} regions" }} · ${s.found} plate cameras so far"
                is com.rfsentinel.app.alpr.DeflockBulk.State.CheckingExtras ->
                    "${s.cameras} plate cameras saved · checking OpenStreetMap for more (up to 45 s)..."
                is com.rfsentinel.app.alpr.DeflockBulk.State.Done ->
                    "${s.cameras} plate cameras saved - they work offline and refresh weekly on Wi-Fi."
                is com.rfsentinel.app.alpr.DeflockBulk.State.Failed -> s.reason
                else -> if (last > 0) "Last downloaded " +
                    android.text.format.DateUtils.getRelativeTimeSpanString(last) + "; refreshes weekly on Wi-Fi."
                else "From DeFlock's OpenStreetMap snapshot"
            }
        }

        // Data
        binding.backupSettingsButton.setOnClickListener { backupPicker.launch(com.rfsentinel.app.util.SettingsBackup.fileName()) }
        binding.restoreSettingsButton.setOnClickListener { restorePicker.launch(arrayOf("application/json", "text/plain", "*/*")) }
        // Tools & about (moved here from the main screen's menu).
        binding.checkUpdateButton.setOnClickListener { com.rfsentinel.app.util.UpdateChecker.check(this) }
        binding.aboutButton.setOnClickListener { com.rfsentinel.app.ui.AboutDialog.show(this) }
        binding.exportCrashLogButton.setOnClickListener { com.rfsentinel.app.util.CrashLog.share(this) }
        binding.clearCrashLogButton.setOnClickListener {
            com.rfsentinel.app.util.CrashLog.clear(this)
            Toast.makeText(this, "Crash log cleared", Toast.LENGTH_SHORT).show()
        }

        loaded = true
    }

    override fun onResume() {
        super.onResume()
        // Back from the theme maker: its themes may have changed.
        if (loaded) buildThemeList()
        updateUsbPickers()
        showNote(aircraftStatusText, com.rfsentinel.app.online.OnlineWatch.aircraftStatus)
        showNote(wazeStatusText, com.rfsentinel.app.online.OnlineWatch.wazeStatus)
    }

    private fun confirm(title: String, message: String, action: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(title)
            .setMessage(message)
            .setPositiveButton("Clear") { _, _ -> action() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Settings save themselves: whenever this screen is left (back, home, another screen). */
    /** A restored backup is in place: leaving Settings must not write the old on-screen values over it. */
    private var restored = false

    override fun onPause() {
        if (restored) { super.onPause(); return }
        saveSecrets()
        // Leaving Settings ends any sound preview.
        com.rfsentinel.app.util.AlertPlayer.stopPreview()
        super.onPause()
        if (loaded) save()
    }

    private fun save() {
        Prefs.setAutoStartOnBoot(this, binding.bootSwitch.isChecked)
        Prefs.setAutoStartOnOpen(this, binding.openStartSwitch.isChecked)
        Prefs.setCarAutoStart(this, binding.carAutoSwitch.isChecked)

        categorySwitches.forEach { (c, sw) -> Prefs.setCategoryEnabled(this, c, sw.isChecked) }
        mappedCamerasSwitch?.let { if (moved(it)) Prefs.setMappedCameras(this, it.isChecked) }
        wazeKeyInput?.let { input ->
            val key = input.text.toString().trim()
            val name = com.rfsentinel.app.online.OnlineWatch.WAZE_KEY_NAME
            if (key != com.rfsentinel.app.util.SecureStore.get(this, name).orEmpty()) com.rfsentinel.app.util.SecureStore.put(this, name, key)
        }

        Prefs.setAlertThreshold(this, intArrayOf(0, 50, 80).getOrElse(binding.thresholdGroup.checkedIndex) { 50 })
        Prefs.setSoundEnabled(this, binding.soundSwitch.isChecked)
        Prefs.setDetectorSound(this, binding.detectorSoundSwitch.isChecked)
        Prefs.setStartupSweep(this, binding.startupSweepSwitch.isChecked)
        Prefs.setGpsVoice(this, binding.gpsVoiceSwitch.isChecked)
        Prefs.setVibrateEnabled(this, binding.vibrateSwitch.isChecked)
        Prefs.setCarMessages(this, binding.carMessagesSwitch.isChecked)
        Prefs.setVoiceEnabled(this, binding.voiceSwitch.isChecked)
        Prefs.setShortVoice(this, binding.shortVoiceSwitch.isChecked)
        Prefs.setDiscreetMode(this, binding.discreetSwitch.isChecked)
        Prefs.setThreatBubble(this, binding.bubbleSwitch.isChecked)
        if (!binding.bubbleSwitch.isChecked) com.rfsentinel.app.ui.ThreatBubble.hide(this)
        Prefs.setFloatingMap(this, binding.floatingMapSwitch.isChecked)
        if (!binding.floatingMapSwitch.isChecked) com.rfsentinel.app.ui.FloatingMap.hide(this)

        Prefs.setScreenMode(this, Prefs.ScreenMode.entries.getOrElse(binding.screenModeGroup.checkedIndex) { Prefs.ScreenMode.ON_WHILE_CHARGING })
        com.rfsentinel.app.ui.ScreenAwake.apply(this)
        Prefs.setKnownAlprAlerts(this, binding.knownAlprSwitch.isChecked)
        Prefs.setCellChangeAlerts(this, binding.cellChangeSwitch.isChecked)
        Prefs.setSpeedCameraAlerts(this, binding.speedCameraSwitch.isChecked)
        if (binding.autoCamerasSwitch.isChecked != Prefs.autoCameras(this)) Prefs.setCamerasAsked(this, true)
        Prefs.setAutoCameras(this, binding.autoCamerasSwitch.isChecked)
        // Turning the check on or off here answers the one-time question too.
        if (binding.autoUpdateSwitch.isChecked != Prefs.autoUpdateCheck(this)) Prefs.setUpdateCheckAsked(this, true)
        Prefs.setAutoUpdateCheck(this, binding.autoUpdateSwitch.isChecked)
        Prefs.setUpdatePrereleases(this, binding.prereleaseSwitch.isChecked)

        // Re-deliver a start command so a running scanner picks up the changes.
        if (ScanForegroundService.isRunning) ScanForegroundService.start(this)
    }

    override fun onSupportNavigateUp(): Boolean {
        finish()
        return true
    }
}
