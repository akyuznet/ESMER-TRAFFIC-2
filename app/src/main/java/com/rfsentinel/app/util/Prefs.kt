package com.rfsentinel.app.util

import android.content.Context
import androidx.core.content.edit
import com.rfsentinel.app.detect.Category

object Prefs {
    private const val NAME = "rf_sentinel_prefs"

    private fun sp(context: Context) = context.getSharedPreferences(NAME, Context.MODE_PRIVATE)
    private fun bool(c: Context, key: String, def: Boolean) = sp(c).getBoolean(key, def)
    private fun setBool(c: Context, key: String, v: Boolean) = sp(c).edit { putBoolean(key, v) }
    private fun int(c: Context, key: String, def: Int) = sp(c).getInt(key, def)
    private fun setInt(c: Context, key: String, v: Int) = sp(c).edit { putInt(key, v) }

    // ---- Scanning -------------------------------------------------------------

    fun autoStartOnBoot(context: Context): Boolean = bool(context, "auto_start_boot", false)
    fun setAutoStartOnBoot(context: Context, value: Boolean) = setBool(context, "auto_start_boot", value)
    /** Start scanning each time the app is opened (Settings > Auto-start > When the app opens). */
    fun autoStartOnOpen(context: Context): Boolean = bool(context, "auto_start_open", true)
    fun setAutoStartOnOpen(context: Context, value: Boolean) = setBool(context, "auto_start_open", value)

    // ---- Detection ------------------------------------------------------------

    /**
     * ESMER-TRAFFIC2 leaves out the cell network features (cell towers, fake-tower checks, tower-change alerts): every
     * screen, setting and check for them is hidden or off. The code stays; true brings them all back.
     */
    const val CELL_NETWORK = false

    /**
     * ESMER-TRAFFIC2 leaves out the RTL-SDR radio integration: radio sweeps, P25 talkgroups, pagers, tyre sensors and
     * ADS-B from a USB dongle. Hidden or off; true brings it back. (Police aircraft from the online feeds stay.)
     */
    const val SDR = false

    /** ESMER-TRAFFIC2 leaves out police aircraft (the online ADS-B feeds): not polled, no alerts, no settings, chip or map layer. */
    const val AIRCRAFT = false

    fun categoryEnabled(context: Context, category: Category): Boolean =
        (CELL_NETWORK || category != Category.CELL_ANOMALY) && (SDR || category != Category.RADIO) &&
            (AIRCRAFT || category != Category.AIRCRAFT) && bool(context, "cat_" + category.name, category.defaultEnabled)

    fun setCategoryEnabled(context: Context, category: Category, value: Boolean) =
        setBool(context, "cat_" + category.name, value)

    /** The ways a category doesn't alert you (Settings › What to detect): banner, sound, voice, vibration, radar beep. */
    fun categoryAlertsOff(context: Context, category: Category): Set<com.rfsentinel.app.data.AlertKind> =
        (sp(context).getString("cat_alerts_off_" + category.name, null)?.let { com.rfsentinel.app.data.AlertKind.parse(it) }
            ?: emptySet()).let {
            // Saved before these had no Beep chip: Beep off meant "stop the beeping", which is their alert sound.
            if (category in BEEP_WAS_SOUND && com.rfsentinel.app.data.AlertKind.BEEP in it)
                it - com.rfsentinel.app.data.AlertKind.BEEP + com.rfsentinel.app.data.AlertKind.SOUND
            else if (!hasRadarTicks(category)) it - com.rfsentinel.app.data.AlertKind.BEEP else it
        }

    private val BEEP_WAS_SOUND = setOf(Category.AIRCRAFT, Category.POLICE_REPORT, Category.GNSS, Category.CELL_ANOMALY)

    fun setCategoryAlertsOff(context: Context, category: Category, off: Set<com.rfsentinel.app.data.AlertKind>) = sp(context).edit {
        val key = "cat_alerts_off_" + category.name
        val kept = if (hasRadarTicks(category)) off else off - com.rfsentinel.app.data.AlertKind.BEEP
        // "" = all alerts on, kept so a category with alerts off by default stays on once you turn them on.
        putString(key, com.rfsentinel.app.data.AlertKind.format(kept) ?: "")
    }

    /** Radar beeps tick only for a TETRA radio the RTL-SDR hears; other alerts have none. */
    fun hasRadarTicks(category: Category) = category == Category.RADIO

    // ---- Alerts ---------------------------------------------------------------

    fun soundEnabled(context: Context): Boolean = bool(context, "sound_enabled", true)
    fun setSoundEnabled(context: Context, value: Boolean) = setBool(context, "sound_enabled", value)

    /** Which phone volume alert sounds and the alert voice follow. In the car they always use the car's speakers. */
    enum class AlertVolume(val usage: Int) {
        NAVIGATION(android.media.AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE),
        MEDIA(android.media.AudioAttributes.USAGE_MEDIA),
        ALARM(android.media.AudioAttributes.USAGE_ALARM),
        NOTIFICATION(android.media.AudioAttributes.USAGE_NOTIFICATION),
        RING(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
    }
    fun alertVolume(context: Context): AlertVolume =
        runCatching { AlertVolume.valueOf(sp(context).getString("alert_volume", null)!!) }.getOrDefault(AlertVolume.NAVIGATION)
    fun setAlertVolume(context: Context, v: AlertVolume) = sp(context).edit { putString("alert_volume", v.name) }

    /**
     * How loud alerts play, in percent of the volume they follow ([AlertVolume] on the phone, the car's in the car):
     * [MIN_ALERT_LEVEL]..100, 100 = full (as before these existed). Critical: Strong alerts, something following you and
     * the close warning. Normal: every other alert, Waze call-outs and spoken status. Each
     * covers the alert sound and the alert voice; driving directions aren't alerts and stay at full.
     */
    fun alertLevelNormal(context: Context): Int = int(context, "alert_level_normal", 100).coerceIn(MIN_ALERT_LEVEL, 100)
    fun setAlertLevelNormal(context: Context, percent: Int) = setInt(context, "alert_level_normal", percent.coerceIn(MIN_ALERT_LEVEL, 100))
    fun alertLevelCritical(context: Context): Int = int(context, "alert_level_critical", 100).coerceIn(MIN_ALERT_LEVEL, 100)
    fun setAlertLevelCritical(context: Context, percent: Int) = setInt(context, "alert_level_critical", percent.coerceIn(MIN_ALERT_LEVEL, 100))
    const val MIN_ALERT_LEVEL = 10
    /** The critical or normal alerts volume as a gain on the sound (0.1..1). */
    fun alertGain(context: Context, critical: Boolean): Float =
        (if (critical) alertLevelCritical(context) else alertLevelNormal(context)) / 100f

    fun vibrateEnabled(context: Context): Boolean = bool(context, "vibrate_enabled", true)
    fun setVibrateEnabled(context: Context, value: Boolean) = setBool(context, "vibrate_enabled", value)

    /** Speak the alert ("Axon body camera nearby") via text-to-speech. */
    fun voiceEnabled(context: Context): Boolean = bool(context, "voice_enabled", false)
    fun setVoiceEnabled(context: Context, value: Boolean) = setBool(context, "voice_enabled", value)
    /** Speech rate for spoken alerts (1.0 = the engine's normal speed). */
    fun voiceRate(context: Context): Float = sp(context).getFloat("voice_rate", 1.0f)

    /** Extra loudness for spoken alerts, in dB (0..15): music in the car is often much louder than the voice. */
    fun voiceBoostDb(context: Context): Int = int(context, "voice_boost_db", 6).coerceIn(0, MAX_VOICE_BOOST_DB)
    fun setVoiceBoostDb(context: Context, db: Int) = setInt(context, "voice_boost_db", db.coerceIn(0, MAX_VOICE_BOOST_DB))
    const val MAX_VOICE_BOOST_DB = 15

    /** Pause music (instead of only lowering it) while an alert is spoken. */
    fun voicePausesMusic(context: Context): Boolean = bool(context, "voice_pauses_music", false)
    fun setVoicePausesMusic(context: Context, value: Boolean) = setBool(context, "voice_pauses_music", value)
    fun setVoiceRate(context: Context, rate: Float) = sp(context).edit { putFloat("voice_rate", rate) }
    /** Voice pitch for spoken alerts (1.0 = the voice's own; lower sounds deeper and calmer). */
    /** Warn on entering or approaching a NSW school zone while it's running (on by default). */
    fun schoolZoneAlerts(context: Context): Boolean = bool(context, "school_zone_alerts", true)
    fun setSchoolZoneAlerts(context: Context, value: Boolean) = setBool(context, "school_zone_alerts", value)
    /** NSW school zones drawn on the maps, highlighted while running (on by default). */
    fun showSchoolZones(context: Context): Boolean = bool(context, "map_school_zones", true)
    fun setShowSchoolZones(context: Context, value: Boolean) = setBool(context, "map_school_zones", value)
    /** The loud second warning when still over the limit ~5 s before a speed camera or police (on by default). */
    fun closeWarning(context: Context): Boolean = bool(context, "close_warning", true)
    /** Cameras and Waze police off the road you're on (a cross street, a parallel road) show and wave, but say nothing. */
    fun voiceOnlyOnRoad(context: Context): Boolean = bool(context, "voice_only_on_road", true)
    fun setVoiceOnlyOnRoad(context: Context, value: Boolean) = setBool(context, "voice_only_on_road", value)
    /** How far from your road (metres) a camera or report can be and still count as on it. */
    fun onRoadToleranceM(context: Context): Int = int(context, "on_road_tolerance_m", ON_ROAD_DEFAULT_M).coerceIn(ON_ROAD_RANGE)
    fun setOnRoadToleranceM(context: Context, value: Int) = setInt(context, "on_road_tolerance_m", value.coerceIn(ON_ROAD_RANGE))
    const val ON_ROAD_DEFAULT_M = 40
    /** The centre alert box ([com.rfsentinel.app.ui.CenterAlert]). */
    fun centerAlert(context: Context): Boolean = bool(context, "center_alert", true)
    fun setCenterAlert(context: Context, value: Boolean) = setBool(context, "center_alert", value)
    fun centerAlertSeconds(context: Context): Int = int(context, "center_alert_s", 5).coerceIn(CENTER_ALERT_S_RANGE)
    fun setCenterAlertSeconds(context: Context, value: Int) = setInt(context, "center_alert_s", value.coerceIn(CENTER_ALERT_S_RANGE))
    val CENTER_ALERT_S_RANGE = 2..15
    /** The box's width, in % of the screen's width. */
    fun centerAlertWidthPct(context: Context): Int = int(context, "center_alert_w", 86).coerceIn(CENTER_ALERT_W_RANGE)
    fun setCenterAlertWidthPct(context: Context, value: Int) = setInt(context, "center_alert_w", value.coerceIn(CENTER_ALERT_W_RANGE))
    val CENTER_ALERT_W_RANGE = 40..100
    /** The box's height, in % of the screen's height; 0 = just fits its text. */
    fun centerAlertHeightPct(context: Context): Int = int(context, "center_alert_h", 0).let { if (it == 0) 0 else it.coerceIn(CENTER_ALERT_H_RANGE) }
    fun setCenterAlertHeightPct(context: Context, value: Int) = setInt(context, "center_alert_h", if (value < CENTER_ALERT_H_RANGE.first) 0 else value.coerceIn(CENTER_ALERT_H_RANGE))
    val CENTER_ALERT_H_RANGE = 15..90
    /** The box's text size, in % of normal; before the slider, the three sizes were 100, 130 and 160. */
    fun centerAlertTextPct(context: Context): Int {
        val p = int(context, "center_alert_text_pct", -1)
        if (p > 0) return p.coerceIn(CENTER_ALERT_TEXT_RANGE)
        return when (centerAlertTextSize(context)) { 0 -> 100; 2 -> 160; else -> 130 }
    }
    fun setCenterAlertTextPct(context: Context, value: Int) = setInt(context, "center_alert_text_pct", value.coerceIn(CENTER_ALERT_TEXT_RANGE))
    val CENTER_ALERT_TEXT_RANGE = 60..300
    /** 0 normal, 1 large, 2 extra large (older setting; see [centerAlertTextPct]). */
    fun centerAlertTextSize(context: Context): Int = int(context, "center_alert_text", 1).coerceIn(0, 2)
    fun setCenterAlertTextSize(context: Context, value: Int) = setInt(context, "center_alert_text", value.coerceIn(0, 2))
    fun centerAlertColor(context: Context, kind: com.rfsentinel.app.ui.CenterAlert.Kind): Int =
        int(context, "center_alert_color_" + kind.key, kind.defaultColor)
    fun setCenterAlertColor(context: Context, kind: com.rfsentinel.app.ui.CenterAlert.Kind, color: Int) =
        setInt(context, "center_alert_color_" + kind.key, color)
    val ON_ROAD_RANGE = 20..150
    fun setCloseWarning(context: Context, value: Boolean) = setBool(context, "close_warning", value)
    fun voicePitch(context: Context): Float = sp(context).getFloat("voice_pitch", 1.0f)
    fun setVoicePitch(context: Context, pitch: Float) = sp(context).edit { putFloat("voice_pitch", pitch) }
    /** The alert sound ([com.rfsentinel.app.util.Beeper.STYLE_NAMES]): 0 = classic beeps / radar-detector effect, 1-5 calm sounds, 6 none. */
    fun alertSoundStyle(context: Context): Int = int(context, "alert_sound_style", 0).coerceIn(0, com.rfsentinel.app.util.Beeper.STYLE_COUNT - 1)
    fun setAlertSoundStyle(context: Context, style: Int) = setInt(context, "alert_sound_style", style.coerceIn(0, com.rfsentinel.app.util.Beeper.STYLE_COUNT - 1))
    /** The chosen speech-engine voice (null = best English voice on the phone). */
    fun voiceName(context: Context): String? = sp(context).getString("voice_name", null)
    fun setVoiceName(context: Context, name: String?) = sp(context).edit {
        if (name == null) remove("voice_name") else putString("voice_name", name)
    }

    /** Master mute for alert sound and voice (phone menu and Android Auto button). Vibration unaffected. */
    /** The user read and accepted the Waze / OpenWeb Ninja use-at-your-own-risk warning. */
    fun wazeAccepted(context: Context): Boolean = bool(context, "waze_accepted", false)
    fun setWazeAccepted(context: Context, value: Boolean) = setBool(context, "waze_accepted", value)

    /** Waze backend: "ninja" (OpenWeb Ninja key, default) or "direct" (Waze app protocol, anonymous account). */
    const val WAZE_NINJA = "ninja"
    const val WAZE_DIRECT = "direct"
    fun wazeBackend(context: Context): String =
        if (sp(context).getString("waze_backend", WAZE_NINJA) == WAZE_DIRECT) WAZE_DIRECT else WAZE_NINJA
    fun setWazeBackend(context: Context, value: String) = sp(context).edit { putString("waze_backend", value) }
    /** How far away (km, 1-20, default 5) Waze reports are drawn on the map. */
    fun wazeViewKm(context: Context): Int = int(context, "waze_view_km", 5).coerceIn(1, 20)
    fun setWazeViewKm(context: Context, km: Int) = setInt(context, "waze_view_km", km.coerceIn(1, 20))
    /** The distances the Waze alert-range slider steps through, in metres (100 m up to 10 km). */
    val WAZE_ALERT_STEPS_M = intArrayOf(100, 200, 300, 500, 750, 1000, 1500, 2000, 3000, 5000, 7500, 10000)
    /** How close (metres, default 2000) a Waze report must be to alert, independent of the view range. */
    fun wazeAlertM(context: Context): Int {
        val m = int(context, "waze_alert_m", 2000)
        return WAZE_ALERT_STEPS_M.minByOrNull { kotlin.math.abs(it - m) } ?: 2000
    }
    fun setWazeAlertM(context: Context, m: Int) = setInt(context, "waze_alert_m", m)
    /** The alert distance at highway speed, where reports come up sooner. Follows [wazeAlertM] until set. */
    fun wazeFastAlertM(context: Context): Int {
        val m = int(context, "waze_fast_alert_m", wazeAlertM(context))
        return WAZE_ALERT_STEPS_M.minByOrNull { kotlin.math.abs(it - m) } ?: 2000
    }
    fun setWazeFastAlertM(context: Context, m: Int) = setInt(context, "waze_fast_alert_m", m)
    /** How far around you reports are asked for: the view range or an alert distance, whichever is widest. */
    fun wazeReachM(context: Context): Int = maxOf(wazeViewKm(context) * 1000, wazeAlertM(context), wazeFastAlertM(context))
    /** "100 m", "750 m", "1.5 km", "10 km". */
    fun formatRange(m: Int): String = if (Units.imperial) Units.length(m.toDouble())
        else if (m < 1000) "$m m" else if (m % 1000 == 0) "${m / 1000} km" else "${m / 1000.0} km"
    /** How often Waze is asked for reports, in seconds: each backend has its own steps and default. */
    val WAZE_DIRECT_INTERVALS_S get() = com.rfsentinel.app.online.WazeTiming.DIRECT_STEPS_S
    val WAZE_NINJA_INTERVALS_S get() = com.rfsentinel.app.online.WazeTiming.NINJA_STEPS_S
    private fun wazeIntervalKey(direct: Boolean) = if (direct) "waze_interval_direct_s" else "waze_interval_ninja_s"
    fun wazeIntervalS(context: Context, direct: Boolean): Int {
        val steps = com.rfsentinel.app.online.WazeTiming.steps(direct)
        val v = int(context, wazeIntervalKey(direct),
            if (direct) com.rfsentinel.app.online.WazeTiming.DIRECT_DEFAULT_S else com.rfsentinel.app.online.WazeTiming.NINJA_DEFAULT_S)
        return steps.minByOrNull { kotlin.math.abs(it - v) } ?: steps[0]
    }
    fun setWazeIntervalS(context: Context, direct: Boolean, seconds: Int) = setInt(context, wazeIntervalKey(direct), seconds)
    /** "15 s", "90 s", "2 min", "10 min". */
    fun formatInterval(seconds: Int): String = if (seconds < 120) "$seconds s" else "${seconds / 60} min"

    /** Slower checks when parked and faster on fast roads (Waze direct only). On by default. */
    fun wazeAdaptive(context: Context): Boolean = bool(context, "waze_adaptive", true)
    fun setWazeAdaptive(context: Context, value: Boolean) = setBool(context, "waze_adaptive", value)
    /** Alert only for reports that are not behind you while you drive. Off by default. */
    fun wazeAheadOnly(context: Context): Boolean = bool(context, "waze_ahead_only", false)
    fun setWazeAheadOnly(context: Context, value: Boolean) = setBool(context, "waze_ahead_only", value)
    /** With "only ahead" on, reports that are not on your way are left off the list (the map keeps them). On by default. */
    fun wazeHideOffWay(context: Context): Boolean = bool(context, "waze_hide_off_way", true)
    fun setWazeHideOffWay(context: Context, value: Boolean) = setBool(context, "waze_hide_off_way", value)
    /** Speak again as a report gets closer (1 km, 500 m, 200 m). On by default. */
    fun wazeApproach(context: Context): Boolean = bool(context, "waze_approach", true)
    fun setWazeApproach(context: Context, value: Boolean) = setBool(context, "waze_approach", value)
    /** Waze checks paused from the Waze status screen (nothing is asked or shown). */
    fun wazePaused(context: Context): Boolean = bool(context, "waze_paused", false)
    fun setWazePaused(context: Context, value: Boolean) = setBool(context, "waze_paused", value)
    /** What an alert of one Waze event type does: sound and voice, a notification only, or nothing beyond the list and map. */
    fun wazeLevel(context: Context, type: com.rfsentinel.app.online.WazePolice.Type): com.rfsentinel.app.online.WazePolice.Level {
        val levels = com.rfsentinel.app.online.WazePolice.Level.entries
        return levels.getOrNull(int(context, "waze_level_${type.name}", type.defaultLevel.ordinal)) ?: type.defaultLevel
    }
    fun setWazeLevel(context: Context, type: com.rfsentinel.app.online.WazePolice.Type, level: com.rfsentinel.app.online.WazePolice.Level) =
        setInt(context, "waze_level_${type.name}", level.ordinal)

    /** Which Waze event kinds to alert on (WazePolice.Type names); police only by default. */
    fun wazeTypes(context: Context): Set<String> =
        sp(context).getStringSet("waze_types", null)?.takeIf { it.isNotEmpty() } ?: setOf("POLICE")
    fun setWazeTypes(context: Context, value: Set<String>) = sp(context).edit { putStringSet("waze_types", value) }

    /** The user read and accepted the warning that "direct" sends a (blurred) position to Waze, a Google service. */
    fun wazeDirectAccepted(context: Context): Boolean = bool(context, "waze_direct_accepted", false)
    fun setWazeDirectAccepted(context: Context, value: Boolean) = setBool(context, "waze_direct_accepted", value)
    /** True when the chosen Waze backend's warning has been accepted. */
    fun wazeReady(context: Context): Boolean =
        wazeAccepted(context) && (wazeBackend(context) != WAZE_DIRECT || wazeDirectAccepted(context))

    fun alertsMuted(context: Context): Boolean = bool(context, "alerts_muted", false)
    fun setAlertsMuted(context: Context, value: Boolean) = setBool(context, "alerts_muted", value)

    /** Alert sound and voice snoozed until this time (the toolbar speaker, a notification's Mute, the car); 0 = not snoozed. */
    fun alertsSnoozedUntil(context: Context): Long = sp(context).getLong("alerts_snoozed_until", 0L)
    fun setAlertsSnoozedUntil(context: Context, time: Long) = sp(context).edit { putLong("alerts_snoozed_until", time) }

    /** How long a snooze lasts, in minutes (one of [SNOOZE_CHOICES]; 30 as before). */
    fun snoozeMinutes(context: Context): Int = int(context, "snooze_minutes", 30).let { m -> if (m in SNOOZE_CHOICES) m else 30 }
    fun setSnoozeMinutes(context: Context, minutes: Int) = setInt(context, "snooze_minutes", minutes)
    val SNOOZE_CHOICES = listOf(5, 10, 15, 30, 60)

    /** Muted, or snoozed for a while: no alert sound or voice. */
    fun alertsSilenced(context: Context, now: Long = System.currentTimeMillis()): Boolean =
        alertsMuted(context) || now < alertsSnoozedUntil(context)

    /** Speak alerts whenever Android Auto is connected, even if phone voice alerts are off. */
    fun carVoice(context: Context): Boolean = bool(context, "car_voice", true)
    fun setCarVoice(context: Context, value: Boolean) = setBool(context, "car_voice", value)

    /** Alerts as messages on the Android Auto screen; off = sound and voice only while in the car. */
    fun carMessages(context: Context): Boolean = bool(context, "car_messages", true)
    fun setCarMessages(context: Context, value: Boolean) = setBool(context, "car_messages", value)

    /** Minimum confidence (0-100) that sounds an alert; weaker matches are only highlighted. */
    fun alertThreshold(context: Context): Int = int(context, "alert_threshold", 50)
    fun setAlertThreshold(context: Context, value: Int) = setInt(context, "alert_threshold", value)
    /** [category]'s own threshold (What to detect › its ▾), or null to follow [alertThreshold]. */
    fun categoryThreshold(context: Context, category: Category): Int? =
        int(context, "cat_threshold_" + category.name, -1).takeIf { it >= 0 }
    fun setCategoryThreshold(context: Context, category: Category, value: Int?) = sp(context).edit {
        if (value == null) remove("cat_threshold_" + category.name) else putInt("cat_threshold_" + category.name, value)
    }
    /** The threshold that sounds an alert for [category]: its own if set, else the Alerts setting. */
    fun alertThreshold(context: Context, category: Category): Int = categoryThreshold(context, category) ?: alertThreshold(context)

    /** Hide what was detected on the lock screen and in the status notification. */
    fun discreetMode(context: Context): Boolean = bool(context, "discreet_mode", false)
    fun setDiscreetMode(context: Context, value: Boolean) = setBool(context, "discreet_mode", value)


    // ---- Location -------------------------------------------------------------

    fun gpsTaggingEnabled(context: Context): Boolean = bool(context, "gps_tagging_enabled", false)
    fun setGpsTaggingEnabled(context: Context, value: Boolean) = setBool(context, "gps_tagging_enabled", value)

    /**
     * How the app turns: NORMAL follows auto-rotate (never upside down on phones like the Pixel), ALL_WAYS
     * follows auto-rotate including upside down, UPSIDE_DOWN always has the USB-C port at the top.
     */
    enum class Rotation { NORMAL, ALL_WAYS, UPSIDE_DOWN }

    fun rotation(context: Context): Rotation =
        sp(context).getString("rotation_mode", null)?.let { v -> Rotation.entries.firstOrNull { it.name == v } }
            // The earlier on/off switch.
            ?: if (bool(context, "upside_down", false)) Rotation.UPSIDE_DOWN else Rotation.NORMAL
    fun setRotation(context: Context, value: Rotation) = sp(context).edit { putString("rotation_mode", value.name) }

    /** How tall the match history's rows are (Settings › Appearance › List size). */
    enum class ListSize { REGULAR, COMPACT, DENSE }

    fun listSize(context: Context): ListSize =
        sp(context).getString("list_size", null)?.let { v -> ListSize.entries.firstOrNull { it.name == v } } ?: ListSize.REGULAR
    fun setListSize(context: Context, value: ListSize) = sp(context).edit { putString("list_size", value.name) }

    fun fullscreen(context: Context): Boolean = bool(context, "fullscreen", false)
    fun setFullscreen(context: Context, value: Boolean) = setBool(context, "fullscreen", value)

    /** Tire sensors (RTL-SDR): warn when a car's sensors keep moving with you (on by default). */
    fun followerAlerts(context: Context): Boolean = bool(context, "follower_alerts", true)

    /** Start recording a trace automatically whenever scanning starts. */
    /** Warn when approaching a plate reader mapped in OpenStreetMap (needs downloaded data). */
    /** Alerts for cameras mapped in OpenStreetMap, apart from detected ones. Follows the plate camera switch until set. */
    fun mappedCameras(context: Context): Boolean = bool(context, "mapped_cameras", categoryEnabled(context, Category.ALPR))
    fun setMappedCameras(context: Context, value: Boolean) = setBool(context, "mapped_cameras", value)
    fun knownAlprAlerts(context: Context): Boolean = bool(context, "known_alpr_alerts", true)
    fun setKnownAlprAlerts(context: Context, value: Boolean) = setBool(context, "known_alpr_alerts", value)
    /** Warn when approaching a speed or red-light camera mapped in OpenStreetMap. */
    fun speedCameraAlerts(context: Context): Boolean = bool(context, "speed_camera_alerts", true)
    fun setSpeedCameraAlerts(context: Context, value: Boolean) = setBool(context, "speed_camera_alerts", value)
    /** Warn when you stay over the posted speed limit (Settings > Known cameras). */
    fun overSpeedAlerts(context: Context): Boolean = bool(context, "over_speed_alerts", true)
    fun setOverSpeedAlerts(context: Context, value: Boolean) = setBool(context, "over_speed_alerts", value)
    /** How far over the limit (km/h) before the over-speed warning. */
    fun overSpeedDeltaKmh(context: Context): Int =
        sp(context).getInt("over_speed_delta_kmh", com.rfsentinel.app.limits.OverSpeed.DEFAULT_DELTA_KMH)
            .coerceIn(com.rfsentinel.app.limits.OverSpeed.DELTA_RANGE)
    /** No over-speed warning below this speed (km/h); 0 = always warn. */
    fun overSpeedMinKmh(context: Context): Int =
        sp(context).getInt("over_speed_min_kmh", com.rfsentinel.app.limits.OverSpeed.DEFAULT_MIN_SPEED_KMH)
            .coerceIn(com.rfsentinel.app.limits.OverSpeed.MIN_SPEED_RANGE)
    fun setOverSpeedMinKmh(context: Context, value: Int) =
        sp(context).edit().putInt("over_speed_min_kmh", value.coerceIn(com.rfsentinel.app.limits.OverSpeed.MIN_SPEED_RANGE)).apply()
    fun setOverSpeedDeltaKmh(context: Context, value: Int) =
        sp(context).edit().putInt("over_speed_delta_kmh", value.coerceIn(com.rfsentinel.app.limits.OverSpeed.DELTA_RANGE)).apply()
    /** Fetch known cameras for the map area on screen (and around you in the car) automatically. */
    /** Radius of "download the cameras around me" (Settings, setup wizard, map menu), in km. */
    /** How far to look for aircraft (ADS-B feeds), 10-50 km. */

    /** Police aircraft from the online ADS-B feeds; off leaves only the RTL-SDR's own receiver (on by default). */
    fun aircraftOnline(context: Context): Boolean = bool(context, "aircraft_online", true)
    fun setAircraftOnline(context: Context, v: Boolean) = setBool(context, "aircraft_online", v)

    /** Alert (sound, voice) for any aircraft circling close, not only police and government ones (off by default). */
    fun aircraftCircling(context: Context): Boolean = bool(context, "aircraft_circling", false)
    fun setAircraftCircling(context: Context, v: Boolean) = setBool(context, "aircraft_circling", v)

    /** How close a police or government aircraft has to be to alert. */
    /** Seconds between two asks to the online ADS-B feeds. */
    fun aircraftPollSec(context: Context): Int = int(context, "aircraft_poll_sec", 60).coerceIn(AIRCRAFT_POLL_MIN, AIRCRAFT_POLL_MAX)
    fun setAircraftPollSec(context: Context, s: Int) = setInt(context, "aircraft_poll_sec", s.coerceIn(AIRCRAFT_POLL_MIN, AIRCRAFT_POLL_MAX))
    // The feeds are free community services: 5 s keeps under their rate limits (adsb.fi: 1 request a second).
    const val AIRCRAFT_POLL_MIN = 5
    const val AIRCRAFT_POLL_MAX = 120

    fun aircraftAlertKm(context: Context): Int = int(context, "aircraft_alert_km", 5).coerceIn(1, 20)
    fun setAircraftAlertKm(context: Context, km: Int) = setInt(context, "aircraft_alert_km", km.coerceIn(1, 20))

    fun aircraftRadiusKm(context: Context): Int = int(context, "aircraft_radius_km", 30).coerceIn(10, 50)
    fun setAircraftRadiusKm(context: Context, km: Int) = setInt(context, "aircraft_radius_km", km.coerceIn(10, 50))

    fun cameraRadiusKm(context: Context): Int = int(context, "camera_radius_km", 100).coerceIn(10, 200)
    fun setCameraRadiusKm(context: Context, km: Int) = setInt(context, "camera_radius_km", km.coerceIn(10, 200))

    /** Fetch the known cameras for the area in view. The FOSS (F-Droid) build fetches nothing until you've said yes. */
    fun autoCameras(context: Context): Boolean =
        bool(context, "auto_cameras", true) && (com.rfsentinel.app.BuildConfig.FLAVOR != "foss" || camerasAsked(context))
    /** Whether the FOSS build asked (once) if it may fetch the known cameras on its own. */
    fun camerasAsked(context: Context): Boolean = bool(context, "cameras_asked", false)
    fun setCamerasAsked(context: Context, value: Boolean) = setBool(context, "cameras_asked", value)
    fun setAutoCameras(context: Context, value: Boolean) = setBool(context, "auto_cameras", value)

    /** Check GitHub for a new release when the app opens. Off by default: it contacts GitHub. */
    fun autoUpdateCheck(context: Context): Boolean = bool(context, "auto_update_check", false)
    fun setAutoUpdateCheck(context: Context, value: Boolean) = setBool(context, "auto_update_check", value)
    /** Update checks also offer GitHub prereleases (test builds), off by default. */
    fun updatePrereleases(context: Context): Boolean = bool(context, "update_prereleases", false)
    fun setUpdatePrereleases(context: Context, value: Boolean) = setBool(context, "update_prereleases", value)
    /** Whether you were asked (once) if the app may check for updates; until then it never checks on its own. */
    fun updateCheckAsked(context: Context): Boolean = bool(context, "update_check_asked", false)
    fun setUpdateCheckAsked(context: Context, value: Boolean) = setBool(context, "update_check_asked", value)
    fun lastUpdateCheck(context: Context): Long = sp(context).getLong("last_update_check", 0L)
    fun setLastUpdateCheck(context: Context, value: Long) = sp(context).edit { putLong("last_update_check", value) }
    /** Where the live map last looked; remembered only with GPS tagging on, like the other saved positions. */
    fun lastMapCenter(context: Context): Pair<Double, Double>? {
        if (!gpsTaggingEnabled(context)) return null
        val parts = sp(context).getString("map_center", null)?.split(',') ?: return null
        val lat = parts.getOrNull(0)?.toDoubleOrNull() ?: return null
        val lon = parts.getOrNull(1)?.toDoubleOrNull() ?: return null
        return lat to lon
    }

    fun saveMapView(context: Context, lat: Double, lon: Double, zoom: Double) = sp(context).edit {
        putFloat("map_zoom", zoom.toFloat())
        if (gpsTaggingEnabled(context)) putString("map_center", "$lat,$lon") else remove("map_center")
    }

    /** The full screen map's filter chip (a [com.rfsentinel.app.ui.MapFilter] name). */
    fun mapFilter(context: Context): String =
        sp(context).getString("map_filter", null) ?: if (bool(context, "map_show_all", true)) "ALL" else "FLAGGED"
    fun setMapFilter(context: Context, name: String) = sp(context).edit { putString("map_filter", name) }

    /** Last destinations picked (newest first, kept on this phone only). */
    fun recentDestinations(context: Context): List<com.rfsentinel.app.nav.Place> = places(context, "recent_destinations")
    fun addRecentDestination(context: Context, d: com.rfsentinel.app.nav.Place) {
        val list = (listOf(d) + recentDestinations(context).filterNot { sameSpot(it, d) }).take(8)
        savePlaces(context, "recent_destinations", list)
    }
    fun clearRecentDestinations(context: Context) = placesSp(context).edit { remove("recent_destinations") }

    // ---- navigation ----

    /**
     * Home, Work, starred and recent places live in a file of their own, which the cloud backup rules leave out
     * (an address is not something to upload to a Google account). Recents used to sit in the main file, which is
     * backed up: they are moved over the first time this is opened.
     */
    private fun placesSp(c: Context): android.content.SharedPreferences {
        val own = c.getSharedPreferences(PLACES_FILE, Context.MODE_PRIVATE)
        val main = sp(c)
        for (key in PLACE_KEYS) if (main.contains(key)) {
            if (!own.contains(key)) main.getString(key, null)?.let { v -> own.edit { putString(key, v) } }
            main.edit { remove(key) }
        }
        return own
    }
    private const val PLACES_FILE = "nav_places"
    private val PLACE_KEYS = listOf("recent_destinations", "nav_home", "nav_work", "nav_favorites")

    private fun places(c: Context, key: String): List<com.rfsentinel.app.nav.Place> = runCatching {
        val json = placesSp(c).getString(key, null) ?: return emptyList()
        com.google.gson.Gson().fromJson(json, Array<com.rfsentinel.app.nav.Place>::class.java).toList()
    }.getOrDefault(emptyList())
    private fun savePlaces(c: Context, key: String, list: List<com.rfsentinel.app.nav.Place>) =
        placesSp(c).edit { putString(key, com.google.gson.Gson().toJson(list)) }
    private fun sameSpot(a: com.rfsentinel.app.nav.Place, b: com.rfsentinel.app.nav.Place) =
        kotlin.math.abs(a.lat - b.lat) < 0.0002 && kotlin.math.abs(a.lon - b.lon) < 0.0002

    /** Home and Work, saved from the search screen (null = not set). Kept on this phone only. */
    fun navHome(context: Context): com.rfsentinel.app.nav.Place? = places(context, "nav_home").firstOrNull()
    fun setNavHome(context: Context, p: com.rfsentinel.app.nav.Place?) =
        if (p == null) placesSp(context).edit { remove("nav_home") } else savePlaces(context, "nav_home", listOf(p))
    fun navWork(context: Context): com.rfsentinel.app.nav.Place? = places(context, "nav_work").firstOrNull()
    fun setNavWork(context: Context, p: com.rfsentinel.app.nav.Place?) =
        if (p == null) placesSp(context).edit { remove("nav_work") } else savePlaces(context, "nav_work", listOf(p))

    /** Starred places. */
    fun navFavorites(context: Context): List<com.rfsentinel.app.nav.Place> = places(context, "nav_favorites")
    fun isNavFavorite(context: Context, p: com.rfsentinel.app.nav.Place) = navFavorites(context).any { sameSpot(it, p) }
    /** Stars [p], or un-stars it when it already is. Returns whether it is a favourite now. */
    fun toggleNavFavorite(context: Context, p: com.rfsentinel.app.nav.Place): Boolean {
        val list = navFavorites(context)
        val now = list.none { sameSpot(it, p) }
        savePlaces(context, "nav_favorites", if (now) (listOf(p) + list).take(40) else list.filterNot { sameSpot(it, p) })
        return now
    }
    /** Gives a starred place your own name; the new place, or null when it isn't starred. */
    fun renameNavFavorite(context: Context, p: com.rfsentinel.app.nav.Place, name: String): com.rfsentinel.app.nav.Place? {
        val list = navFavorites(context)
        val i = list.indexOfFirst { sameSpot(it, p) }.takeIf { it >= 0 } ?: return null
        val renamed = list[i].copy(name = name.trim().ifEmpty { list[i].name })
        savePlaces(context, "nav_favorites", list.toMutableList().also { it[i] = renamed })
        return renamed
    }
    fun clearNavPlaces(context: Context) = placesSp(context).edit { remove("nav_home"); remove("nav_work"); remove("nav_favorites") }

    /** Spoken driving directions (default on). Separate from the alert voice and its mute / snooze. */
    fun navVoice(context: Context): Boolean = bool(context, "nav_voice", true)
    fun setNavVoice(context: Context, v: Boolean) = setBool(context, "nav_voice", v)
    /** While guiding, a map left on "automatic" turns to its night look after sunset (default on). */
    fun navAutoNight(context: Context): Boolean = bool(context, "nav_auto_night", true)
    fun setNavAutoNight(context: Context, v: Boolean) = setBool(context, "nav_auto_night", v)
    /** Starting guidance to a destination starts the scan too (default on); a scan already running is left alone. */
    fun navStartScan(context: Context): Boolean = bool(context, "nav_start_scan", true)
    fun setNavStartScan(context: Context, v: Boolean) = setBool(context, "nav_start_scan", v)
    /** Keep the screen on while guiding (default on, as navigation apps do). */
    fun navKeepScreenOn(context: Context): Boolean = bool(context, "nav_keep_screen_on", true)
    fun setNavKeepScreenOn(context: Context, v: Boolean) = setBool(context, "nav_keep_screen_on", v)
    /** Routes avoid tolls / highways / ferries when these are on (defaults for every route; each can be changed per route). */
    fun navAvoidTolls(context: Context): Boolean = bool(context, "nav_avoid_tolls", false)
    fun setNavAvoidTolls(context: Context, v: Boolean) = setBool(context, "nav_avoid_tolls", v)
    fun navAvoidHighways(context: Context): Boolean = bool(context, "nav_avoid_highways", false)
    fun setNavAvoidHighways(context: Context, v: Boolean) = setBool(context, "nav_avoid_highways", v)
    fun navAvoidFerries(context: Context): Boolean = bool(context, "nav_avoid_ferries", false)
    fun setNavAvoidFerries(context: Context, v: Boolean) = setBool(context, "nav_avoid_ferries", v)
    /** Routes go round the known speed cameras / plate readers (the camera map's), where there is a way round. */
    fun navAvoidSpeedCameras(context: Context): Boolean = bool(context, "nav_avoid_speed_cameras", false)
    fun setNavAvoidSpeedCameras(context: Context, v: Boolean) = setBool(context, "nav_avoid_speed_cameras", v)
    fun navAvoidPlateReaders(context: Context): Boolean = bool(context, "nav_avoid_plate_readers", false)
    fun setNavAvoidPlateReaders(context: Context, v: Boolean) = setBool(context, "nav_avoid_plate_readers", v)
    /**
     * The app's units ([Units]): "auto" (imperial where the phone's region uses miles), "m" or "ft". Before there was one
     * setting for the whole app, navigation had its own ("km" / "mi"): a choice made there carries over.
     */
    fun units(context: Context): String = sp(context).getString("device_units", null)
        ?: when (sp(context).getString("nav_units", null)) { "km" -> "m"; "mi" -> "ft"; else -> "auto" }
    fun setUnits(context: Context, v: String) = sp(context).edit { putString("device_units", v) }

    /** Whether the screen stays on while an RF Sentinel screen is open. */
    enum class ScreenMode { ALWAYS_ON, ON_WHILE_CHARGING, NORMAL }
    fun screenMode(context: Context): ScreenMode =
        runCatching { ScreenMode.valueOf(sp(context).getString("screen_mode", null)!!) }.getOrDefault(ScreenMode.ON_WHILE_CHARGING)
    fun setScreenMode(context: Context, mode: ScreenMode) = sp(context).edit { putString("screen_mode", mode.name) }
    /** When the US & Canada plate readers were last downloaded from DeFlock (0 = never). */
    fun deflockUpdated(context: Context): Long = sp(context).getLong("deflock_updated", 0L)
    fun setDeflockUpdated(context: Context, time: Long) = sp(context).edit { putLong("deflock_updated", time) }
    /** Two- or three-word spoken alerts ("Body cam", "Speed camera, 50") instead of full labels. */
    fun shortVoice(context: Context): Boolean = bool(context, "short_voice", false)
    fun setShortVoice(context: Context, value: Boolean) = setBool(context, "short_voice", value)

    /** Alert each time the phone switches to another serving cell tower (off by default: frequent while driving). */
    fun cellChangeAlerts(context: Context): Boolean = CELL_NETWORK && bool(context, "cell_change_alerts", false)
    fun setCellChangeAlerts(context: Context, value: Boolean) = setBool(context, "cell_change_alerts", value)
    /** Map layer: ordinary CCTV cameras mapped in OpenStreetMap (off by default); private ones on request. */
    fun showCctv(context: Context): Boolean = bool(context, "show_cctv", false)
    fun setShowCctv(context: Context, value: Boolean) = setBool(context, "show_cctv", value)
    fun cctvPrivate(context: Context): Boolean = bool(context, "cctv_private", false)
    fun setCctvPrivate(context: Context, value: Boolean) = setBool(context, "cctv_private", value)

    /** Live map turned to the direction of travel instead of north up (map button; off = north up). */
    fun mapHeadingUp(context: Context): Boolean = bool(context, "map_heading_up", false)
    fun setMapHeadingUp(context: Context, value: Boolean) = setBool(context, "map_heading_up", value)

    fun showCellTowers(context: Context): Boolean = CELL_NETWORK && bool(context, "show_cell_towers", false)
    fun setShowCellTowers(context: Context, value: Boolean) = setBool(context, "show_cell_towers", value)
    fun showKnownAlpr(context: Context): Boolean = bool(context, "show_known_alpr", true)
    fun setShowKnownAlpr(context: Context, value: Boolean) = setBool(context, "show_known_alpr", value)

    /** Start scanning when the phone connects to Android Auto. */
    fun carAutoStart(context: Context): Boolean = bool(context, "car_auto_start", false)
    fun setCarAutoStart(context: Context, value: Boolean) = setBool(context, "car_auto_start", value)
    /** True while the running scan was started by the car (so leaving the car may stop it). */
    fun startedByCar(context: Context): Boolean = bool(context, "started_by_car", false)
    fun setStartedByCar(context: Context, value: Boolean) = setBool(context, "started_by_car", value)
    /** Record a trace while connected to Android Auto. */
    fun carAutoRecord(context: Context): Boolean = bool(context, "car_auto_record", false)
    fun setCarAutoRecord(context: Context, value: Boolean) = setBool(context, "car_auto_record", value)
    /** True while the trace being recorded was started by the car (so leaving the car saves it). */
    fun recordingByCar(context: Context): Boolean = bool(context, "recording_by_car", false)
    fun setRecordingByCar(context: Context, value: Boolean) = setBool(context, "recording_by_car", value)

    /** Floating threat bubble over other apps while scanning. */
    /** Floating mini map with the cameras around you, drawn over other apps while scanning. */
    fun floatingMap(context: Context): Boolean = bool(context, "floating_map", false)
    fun setFloatingMap(context: Context, value: Boolean) = setBool(context, "floating_map", value)

    /** Radar-detector sound style: Ka / K / X style tones, startup sweep, "GPS connected", short voice. */
    fun detectorSound(context: Context): Boolean = bool(context, "detector_sound", false)
    fun setDetectorSound(context: Context, value: Boolean) = setBool(context, "detector_sound", value)

    /**
     * Radar-detector sound effect: 0 = by strength (1 strong, 2 probable, 3 weak, 4 following),
     * 1-4 = always that effect. The proximity beeps use a pulse of the same effect.
     */
    fun detectorEffect(context: Context): Int = int(context, "detector_effect", 0).coerceIn(0, 4)
    fun setDetectorEffect(context: Context, value: Int) = setInt(context, "detector_effect", value.coerceIn(0, 4))

    /** Radar-detector sound style: the power-on sweep when a scan starts (off by default). */
    fun startupSweep(context: Context): Boolean = bool(context, "startup_sweep", false)
    fun setStartupSweep(context: Context, value: Boolean) = setBool(context, "startup_sweep", value)

    /** Radar-detector sound style: say "GPS connected" when the GPS locks (on by default). */
    fun gpsVoice(context: Context): Boolean = bool(context, "gps_voice", true)
    fun setGpsVoice(context: Context, value: Boolean) = setBool(context, "gps_voice", value)

    /** Play the intro sound when a scan starts. */
    fun scanIntro(context: Context): Boolean = bool(context, "scan_intro", false)
    fun setScanIntro(context: Context, value: Boolean) = setBool(context, "scan_intro", value)

    // ---- RTL-SDR radio (Settings > RTL-SDR radio) ----

    private fun str(c: Context, key: String) = sp(c).getString(key, "").orEmpty()
    private fun setStr(c: Context, key: String, v: String) = sp(c).edit { putString(key, v) }

    /** Report a radio from this many dB above the noise (15-50; 30 = the original sensitivity). */
    fun radioMinSnr(context: Context): Int = int(context, "radio_min_snr", com.rfsentinel.app.sdr.RadioWatch.DEFAULT_MIN_SNR)
        .coerceIn(com.rfsentinel.app.sdr.RadioWatch.MIN_SNR_SETTING, com.rfsentinel.app.sdr.RadioWatch.MAX_SNR_SETTING)
    fun setRadioMinSnr(context: Context, v: Int) = setInt(context, "radio_min_snr",
        v.coerceIn(com.rfsentinel.app.sdr.RadioWatch.MIN_SNR_SETTING, com.rfsentinel.app.sdr.RadioWatch.MAX_SNR_SETTING))
    /** Built-in bands switched off ("700", "800", "vhf", "uhf"). */
    fun radioBandsOff(context: Context): Set<String> = sp(context).getStringSet("radio_bands_off", emptySet()).orEmpty()

    /** Also sweep the cellular UPLINK bands for a transmitter travelling near you (experimental, off by default). */
    fun radioCellOn(context: Context): Boolean = bool(context, "radio_cell_on", false)
    fun setRadioCellOn(context: Context, value: Boolean) = setBool(context, "radio_cell_on", value)
    /** Also look for DMR handsets' time slots on the shared bands (experimental, off by default: sweeps take longer). */
    fun radioDmrOn(context: Context): Boolean = bool(context, "radio_dmr_on", false)
    fun setRadioDmrOn(context: Context, value: Boolean) = setBool(context, "radio_dmr_on", value)
    /** Also sweep the TETRA handset band (380-385 MHz); on by default where the phone's region uses TETRA. */
    fun radioTetraOn(context: Context): Boolean = bool(context, "radio_tetra_on", tetraRegion(java.util.Locale.getDefault().country))
    fun setRadioTetraOn(context: Context, value: Boolean) = setBool(context, "radio_tetra_on", value)
    /** TETRA only: every SDR watches 380-385 MHz nonstop and the other SDR scans pause (off by default). */
    fun radioTetraOnly(context: Context): Boolean = bool(context, "radio_tetra_only", false)
    fun setRadioTetraOnly(context: Context, value: Boolean) = setBool(context, "radio_tetra_only", value)
    /** TETRA City mode: only stronger bursts count (off: Highway, the most sensitive). */
    fun radioTetraCity(context: Context): Boolean = bool(context, "radio_tetra_city", false)
    fun setRadioTetraCity(context: Context, value: Boolean) = setBool(context, "radio_tetra_city", value)
    /** Beeps while a TETRA radio is heard, faster as it gets stronger (on by default). */
    fun radioTetraBeep(context: Context): Boolean = bool(context, "radio_tetra_beep", true)
    fun setRadioTetraBeep(context: Context, value: Boolean) = setBool(context, "radio_tetra_beep", value)
    /** Europe's emergency services use TETRA on 380-385 MHz (from the phone's language region, not its location). */
    fun tetraRegion(country: String) = country.uppercase() in TETRA_REGIONS
    private val TETRA_REGIONS = setOf("AT", "BE", "BG", "CH", "CY", "CZ", "DE", "DK", "EE", "ES", "FI", "FR", "GB", "GR", "HR",
        "HU", "IE", "IS", "IT", "LI", "LT", "LU", "LV", "MT", "NL", "NO", "PL", "PT", "RO", "SE", "SI", "SK")
    fun setRadioBandsOff(context: Context, v: Set<String>) = sp(context).edit { putStringSet("radio_bands_off", v) }
    /** Settings › Network SDR: an rtl_tcp server as "host" or "host:port"; empty = off. */
    fun networkSdr(context: Context) = str(context, "network_sdr")
    fun setNetworkSdr(context: Context, v: String) = setStr(context, "network_sdr", v)
    /** The user's own bands, one "start-end MHz label" per line. */
    fun radioCustomBands(context: Context) = str(context, "radio_custom_bands")
    fun setRadioCustomBands(context: Context, v: String) = setStr(context, "radio_custom_bands", v)
    /** Ranges never to report, one "start-end MHz" per line (e.g. a business band). */
    fun radioExcluded(context: Context) = str(context, "radio_excluded")
    fun setRadioExcluded(context: Context, v: String) = setStr(context, "radio_excluded", v)
    /** Frequencies to watch, one "MHz label" per line. */
    fun radioTargets(context: Context) = str(context, "radio_targets")
    fun setRadioTargets(context: Context, v: String) = setStr(context, "radio_targets", v)
    /** Say the frequency (and its name when known) instead of "Radio transmitting nearby". */
    fun radioSpeakFreq(context: Context): Boolean = bool(context, "radio_speak_freq", false)
    fun setRadioSpeakFreq(context: Context, v: Boolean) = setBool(context, "radio_speak_freq", v)
    /** Radio sweep › Play voice transmissions ([com.rfsentinel.app.sdr.SdrRadio.sweepListen]). */
    fun radioListen(context: Context): Boolean = bool(context, "radio_listen", false)
    fun setRadioListen(context: Context, v: Boolean) = setBool(context, "radio_listen", v)
    /** Radio sweep › Record voice transmissions ([com.rfsentinel.app.sdr.SdrRadio.sweepRecord]). */
    fun radioRecord(context: Context): Boolean = bool(context, "radio_record", false)
    fun setRadioRecord(context: Context, v: Boolean) = setBool(context, "radio_record", v)
    /** Call out "closer" / "farther" after the signal moved this many dB (0 = off). */
    fun radioTrendDb(context: Context): Int = int(context, "radio_trend_db", 6).coerceIn(0, 20)
    fun setRadioTrendDb(context: Context, v: Int) = setInt(context, "radio_trend_db", v.coerceIn(0, 20))
    /** A hit matches a named frequency within ± this many kHz. */
    fun radioMatchKhz(context: Context): Int = int(context, "radio_match_khz", 7).coerceIn(1, 50)
    fun setRadioMatchKhz(context: Context, v: Int) = setInt(context, "radio_match_khz", v.coerceIn(1, 50))
    /** The RTL-SDR as an ADS-B aircraft receiver on 1090 MHz (off by default). */
    fun sdrAdsb(context: Context): Boolean = bool(context, "sdr_adsb", false)
    fun setSdrAdsb(context: Context, v: Boolean) { keepSdrSweep(context); setBool(context, "sdr_adsb", v) }
    /** The SDR's radio-activity sweep: on by default, unless ADS-B or P25 was switched on when they replaced it. */
    fun sdrSweep(context: Context): Boolean = bool(context, "sdr_sweep", !sdrAdsb(context) && !bool(context, "sdr_p25", false))
    fun setSdrSweep(context: Context, v: Boolean) = setBool(context, "sdr_sweep", v)
    /** The SDR follows a P25 control channel: on by default where P25 is used (the phone's region is the United States or Canada). */
    fun sdrP25(context: Context): Boolean = bool(context, "sdr_p25",
        java.util.Locale.getDefault().country.uppercase(java.util.Locale.ROOT) in setOf("US", "CA"))
    fun setSdrP25(context: Context, v: Boolean) { keepSdrSweep(context); setBool(context, "sdr_p25", v) }
    /** The SDR decodes pager messages (off by default); they stay in memory ([com.rfsentinel.app.sdr.PagerLog]). */
    fun sdrPager(context: Context): Boolean = bool(context, "sdr_pager", false)
    fun setSdrPager(context: Context, v: Boolean) { keepSdrSweep(context); setBool(context, "sdr_pager", v) }
    /** The SDR listens for tire-pressure sensors (a car following you). Off by default. */
    fun sdrTpms(context: Context): Boolean = bool(context, "sdr_tpms", false)
    fun setSdrTpms(context: Context, v: Boolean) { keepSdrSweep(context); setBool(context, "sdr_tpms", v) }
    /** Your own car's tire sensors ("protocol:id"), learned on the phone so they never alert. */
    fun tpmsOwn(context: Context): Set<String> = sdrPrivate(context).getStringSet("tpms_own", emptySet()).orEmpty()
    fun addTpmsOwn(context: Context, key: String) = sdrPrivate(context).edit { putStringSet("tpms_own", (tpmsOwn(context) + key).toSet()) }
    /** When learning your car's sensors started (0: not yet). */
    fun tpmsLearnAt(context: Context): Long = sdrPrivate(context).getLong("tpms_learn_at", 0L)
    fun setTpmsLearnAt(context: Context, at: Long) = sdrPrivate(context).edit { putLong("tpms_learn_at", at) }
    fun forgetTpmsOwn(context: Context) = sdrPrivate(context).edit { remove("tpms_own"); remove("tpms_learn_at") }
    /** Your car's tire-sensor IDs and the control channels found here: out of cloud backups (res/xml backup rules). */
    private fun sdrPrivate(context: Context) = context.getSharedPreferences("sdr_private", Context.MODE_PRIVATE)
    /** Paging frequencies typed by the user, one per line in MHz: listened to instead of scanning for a channel. */
    fun pagerFreqs(context: Context) = str(context, "pager_freqs")
    fun setPagerFreqs(context: Context, v: String) = sp(context).edit { putString("pager_freqs", v) }
    /** The channel picked on the Pager messages screen, in Hz; 0 listens to all of [pagerFreqs]. */
    fun pagerChannel(context: Context): Long = sp(context).getLong("pager_channel", 0L)
    fun setPagerChannel(context: Context, hz: Long) = sp(context).edit { putLong("pager_channel", hz) }
    /** Pager messages screen: tone-only pages (no text) left out of the list, only counted. */
    fun pagerHideTone(context: Context) = bool(context, "pager_hide_tone", false)
    fun setPagerHideTone(context: Context, v: Boolean) = setBool(context, "pager_hide_tone", v)
    /** The POCSAG speeds to decode; all by default. */
    fun pagerSpeeds(context: Context): Set<Int> = sp(context).getString("pager_speeds", null)
        ?.split(",")?.mapNotNull { it.toIntOrNull() }?.toSet() ?: com.rfsentinel.app.sdr.PagerDemod.SPEEDS
    fun setPagerSpeeds(context: Context, v: Set<Int>) = sp(context).edit { putString("pager_speeds", v.joinToString(",")) }
    /** Capcodes and words that alert ([com.rfsentinel.app.sdr.PagerRules]). */
    fun pagerWatch(context: Context) = str(context, "pager_watch")
    fun setPagerWatch(context: Context, v: String) = sp(context).edit { putString("pager_watch", v) }
    /** Capcodes whose pages are dropped. */
    fun pagerIgnore(context: Context) = str(context, "pager_ignore")
    fun setPagerIgnore(context: Context, v: String) = sp(context).edit { putString("pager_ignore", v) }
    /** Page text in watch alerts: off by default, pages can hold private details. */
    fun pagerAlertText(context: Context): Boolean = bool(context, "pager_alert_text", false)
    fun setPagerAlertText(context: Context, v: Boolean) = setBool(context, "pager_alert_text", v)
    /** The ways pager watch alerts don't alert you; none by default. */
    fun pagerAlertsOff(context: Context): Set<com.rfsentinel.app.data.AlertKind> =
        com.rfsentinel.app.data.AlertKind.parse(sp(context).getString("pager_alerts_off", null))
    fun setPagerAlertsOff(context: Context, off: Set<com.rfsentinel.app.data.AlertKind>) = sp(context).edit {
        com.rfsentinel.app.data.AlertKind.format(off)?.let { putString("pager_alerts_off", it) } ?: remove("pager_alerts_off")
    }
    /** The sweep's default follows the ADS-B and P25 settings: store it before they change, or ticking one would untick it. */
    private fun keepSdrSweep(context: Context) { if (!sp(context).contains("sdr_sweep")) setSdrSweep(context, sdrSweep(context)) }
    /** P25 talkgroups to alert on, "1234 Name" a line ([com.rfsentinel.app.sdr.P25Log.watched]). */
    fun p25Talkgroups(context: Context) = str(context, "p25_talkgroups")
    fun setP25Talkgroups(context: Context, v: String) = setStr(context, "p25_talkgroups", v)
    /** How many days the P25 call log is kept on the phone (0: not kept). */
    fun p25LogDays(context: Context): Int = int(context, "p25_log_days", 14).coerceIn(0, 60)
    fun setP25LogDays(context: Context, days: Int) = setInt(context, "p25_log_days", days.coerceIn(0, 60))
    /** Alert when a talkgroup is much busier than usual for the hour ([com.rfsentinel.app.sdr.P25History.unusual]). Off by default. */
    fun p25Unusual(context: Context): Boolean = bool(context, "p25_unusual", false)
    fun setP25Unusual(context: Context, v: Boolean) = setBool(context, "p25_unusual", v)
    /** After a call starts, listen for a moment where its radio transmits: strong there, the radio is near you. Off by default. */
    fun p25Inputs(context: Context): Boolean = bool(context, "p25_inputs", false)
    fun setP25Inputs(context: Context, v: Boolean) = setBool(context, "p25_inputs", v)
    /** Save the radio signal of clear calls ([com.rfsentinel.app.sdr.P25Record]), for the voice decoder. Off by default. */
    fun p25Record(context: Context): Boolean = bool(context, "p25_record", false)
    fun setP25Record(context: Context, v: Boolean) = setBool(context, "p25_record", v)
    /** Keep the sound of P25 calls played ([com.rfsentinel.app.sdr.P25Record.saveSpeech]). On by default. */
    fun p25SaveCalls(context: Context): Boolean = bool(context, "p25_save_calls", true)
    fun setP25SaveCalls(context: Context, v: Boolean) = setBool(context, "p25_save_calls", v)
    /** Saved calls turned to text by Android's on-device speech recognizer ([com.rfsentinel.app.sdr.P25Transcribe]). */
    fun p25Transcribe(context: Context): Boolean = bool(context, "p25_transcribe", false)
    fun setP25Transcribe(context: Context, v: Boolean) = setBool(context, "p25_transcribe", v)
    /** Which clear P25 calls to play live: 0 none (default), 1 watched talkgroups, 2 all ([com.rfsentinel.app.sdr.SdrRadio.Listen]). */
    fun p25Listen(context: Context): Int = int(context, "p25_listen", 0).coerceIn(0, 2)
    fun setP25Listen(context: Context, v: Int) = setInt(context, "p25_listen", v.coerceIn(0, 2))
    /** P25 talkgroups › long-press: talkgroups whose calls play first and cut others ([com.rfsentinel.app.sdr.SdrRadio.p25Priority]). */
    fun p25Priority(context: Context): Set<Int> = intSet(context, "p25_priority")
    fun setP25Priority(context: Context, v: Set<Int>) = sp(context).edit { putStringSet("p25_priority", v.map { it.toString() }.toSet()) }
    /** P25 talkgroups › long-press › Never play ([com.rfsentinel.app.sdr.SdrRadio.p25Lockout]). */
    fun p25Lockout(context: Context): Set<Int> = intSet(context, "p25_lockout")
    fun setP25Lockout(context: Context, v: Set<Int>) = sp(context).edit { putStringSet("p25_lockout", v.map { it.toString() }.toSet()) }
    private fun intSet(context: Context, key: String): Set<Int> =
        sp(context).getStringSet(key, emptySet()).orEmpty().mapNotNull { it.toIntOrNull() }.toSet()
    /** P25 talkgroups › Mute: listening paused. */
    fun p25Mute(context: Context): Boolean = bool(context, "p25_mute", false)
    fun setP25Mute(context: Context, v: Boolean) = setBool(context, "p25_mute", v)
    /** Seconds the SDR gives [mode] in turn, 30-300 (a first P25 search takes up to about 15 s); defaults to the old shared time. */
    fun sdrTurnS(context: Context, mode: com.rfsentinel.app.sdr.SdrRadio.Mode): Int =
        int(context, "sdr_turn_s_" + mode.name, int(context, "sdr_turn_s", 60)).coerceIn(30, 300)
    fun setSdrTurnS(context: Context, mode: com.rfsentinel.app.sdr.SdrRadio.Mode, v: Int) =
        setInt(context, "sdr_turn_s_" + mode.name, v.coerceIn(30, 300))
    /** Settings › RTL-SDR radio › Stay on activity: a scan that hears something keeps the SDR. Off by default. */
    fun sdrStay(context: Context): Boolean = bool(context, "sdr_stay", false)
    fun setSdrStay(context: Context, v: Boolean) = setBool(context, "sdr_stay", v)
    /** The ways P25 talkgroup alerts don't alert you (Settings › RTL-SDR radio › Talkgroup alerts); none by default. */
    fun p25AlertsOff(context: Context): Set<com.rfsentinel.app.data.AlertKind> =
        com.rfsentinel.app.data.AlertKind.parse(sp(context).getString("p25_alerts_off", null))
    fun setP25AlertsOff(context: Context, off: Set<com.rfsentinel.app.data.AlertKind>) = sp(context).edit {
        com.rfsentinel.app.data.AlertKind.format(off)?.let { putString("p25_alerts_off", it) } ?: remove("p25_alerts_off")
    }

    /** Name hits from RadioReference (needs the user's own Premium login and developer key; off by default). */
    /** SDR log names every frequency, aircraft and page it hears (never page text). Off: counts and levels only. */
    fun sdrLogAll(context: Context): Boolean = bool(context, "sdr_log_all", false)
    fun setSdrLogAll(context: Context, v: Boolean) = setBool(context, "sdr_log_all", v)

    /** Power up the SDR's antenna cable (bias-tee), for an active antenna or amplifier. */
    fun sdrBiasTee(context: Context): Boolean = bool(context, "sdr_bias_tee", false)
    fun setSdrBiasTee(context: Context, v: Boolean) = setBool(context, "sdr_bias_tee", v)
    /** Learn the SDR's frequency error from P25 control channels. */
    fun sdrPpmAuto(context: Context): Boolean = bool(context, "sdr_ppm_auto", true)
    fun setSdrPpmAuto(context: Context, v: Boolean) = setBool(context, "sdr_ppm_auto", v)
    /** The frequency correction last typed or learned, in ppm. */
    fun sdrPpmShown(context: Context): Float = sp(context).getFloat("sdr_ppm", 0f)
    /** [device]: the SDR it was learned on, or "" when typed (then it holds for any SDR). */
    fun setSdrPpm(context: Context, ppm: Float, device: String) = sp(context).edit { putFloat("sdr_ppm", ppm); putString("sdr_ppm_for", device) }
    /** The correction for [device]: typed, or learned on this one; with learning on, another SDR starts from 0. */
    fun sdrPpm(context: Context, device: String): Double {
        val v = sdrPpmShown(context).toDouble()
        if (!sdrPpmAuto(context)) return v
        val on = str(context, "sdr_ppm_for")
        return if (on.isEmpty() || on == device) v else 0.0
    }

    /** P25 › Bands to search for a control channel: [com.rfsentinel.app.sdr.P25Hunt.Band] keys; 700 and 800 MHz by default. */
    fun p25Bands(context: Context): Set<String> =
        sp(context).getStringSet("p25_bands", null)?.takeIf { it.isNotEmpty() } ?: com.rfsentinel.app.sdr.P25Hunt.DEFAULT_KEYS
    fun setP25Bands(context: Context, v: Set<String>) = sp(context).edit { putStringSet("p25_bands", v) }
    /** Control channels found before, newest first (on the phone only): tried before a band scan. */
    fun p25Known(context: Context): List<com.rfsentinel.app.sdr.P25Hunt.Lock> = sdrPrivate(context).getString("p25_known", "").orEmpty().lines().mapNotNull { l ->
        val f = l.split(',')
        val hz = f.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
        com.rfsentinel.app.sdr.P25Hunt.Lock(hz, f.getOrNull(1)?.toIntOrNull(16) ?: 0, f.getOrNull(2) == "lsm")
    }
    fun addP25Known(context: Context, lock: com.rfsentinel.app.sdr.P25Hunt.Lock) {
        // The same channel heard a few kHz apart (dongle drift) is one entry.
        val kept = listOf(lock) + p25Known(context).filter { kotlin.math.abs(it.hz - lock.hz) > 6_250L }
        sdrPrivate(context).edit { putString("p25_known", kept.take(P25_KNOWN).joinToString("\n") { "${it.hz},%X,${if (it.lsm) "lsm" else "c4fm"}".format(it.nac) }) }
    }
    private const val P25_KNOWN = 4

    fun radioReferenceOn(context: Context): Boolean = bool(context, "radio_reference_on", false)
    fun setRadioReferenceOn(context: Context, v: Boolean) = setBool(context, "radio_reference_on", v)

    /** The USB ID of the SDR picked for [kind] ("sdr"), null for Auto ([com.rfsentinel.app.usb.UsbPick]). */
    fun usbPick(context: Context, kind: String): String? = sp(context).getString("usb_pick_$kind", null)
    /** Its name, shown while it's unplugged. */
    fun usbPickName(context: Context, kind: String): String? = sp(context).getString("usb_pick_name_$kind", null)
    fun setUsbPick(context: Context, kind: String, id: String?, name: String?) = sp(context).edit {
        if (id == null) { remove("usb_pick_$kind"); remove("usb_pick_name_$kind") }
        else { putString("usb_pick_$kind", id); putString("usb_pick_name_$kind", name) }
    }

    fun threatBubble(context: Context): Boolean = bool(context, "threat_bubble", false)
    fun setThreatBubble(context: Context, value: Boolean) = setBool(context, "threat_bubble", value)
    const val BUBBLE_DP = 52
    fun threatBubbleDp(context: Context): Int = int(context, "threat_bubble_dp", BUBBLE_DP).coerceIn(36, 100)
    fun setThreatBubbleDp(context: Context, value: Int) = setInt(context, "threat_bubble_dp", value)

    fun autoRecordTrace(context: Context): Boolean = bool(context, "auto_record_trace", false)
    fun setAutoRecordTrace(context: Context, value: Boolean) = setBool(context, "auto_record_trace", value)

    /** Tire sensors (RTL-SDR): how long and how far a car must move with you to warn. */
    fun followMinMinutes(context: Context): Int = int(context, "follow_min_minutes", 10)
    fun followMinMeters(context: Context): Int = int(context, "follow_min_meters", 800)

    // ---- Data -----------------------------------------------------------------

    /** Days to keep logged matches; 0 = forever. */
    fun retentionDays(context: Context): Int = int(context, "retention_days", 90)
    fun setRetentionDays(context: Context, value: Int) = setInt(context, "retention_days", value)

    fun onboardingDone(context: Context): Boolean = bool(context, "setup_wizard_done", false)
    fun setOnboardingDone(context: Context) = setBool(context, "setup_wizard_done", true)

    /** 3D driving view: heading up, tilted in perspective, your position low on screen (map button, third step). */
    fun map3d(context: Context): Boolean = bool(context, "map_3d", false)
    fun setMap3d(context: Context, value: Boolean) = setBool(context, "map_3d", value)

    /** Light or dark map tiles (the map's sun / moon button); null = follow the phone's dark mode. */
    fun mapDark(context: Context): Boolean? =
        if (sp(context).contains("map_dark")) sp(context).getBoolean("map_dark", false) else null
    fun setMapDark(context: Context, value: Boolean) = setBool(context, "map_dark", value)

    /**
     * How close the map follows you: the zoom (vector map's level) at street speed; the 3D driving view
     * pulls back from it as you speed up, the flat views sit half a level wider. 17 is close to Waze.
     */
    const val MAP_ZOOM_WAZE = 17.0
    fun mapDefaultZoom(context: Context): Double =
        sp(context).getFloat("map_default_zoom", MAP_ZOOM_WAZE.toFloat()).toDouble().coerceIn(14.5, 18.5)
    fun setMapDefaultZoom(context: Context, value: Double) = sp(context).edit().putFloat("map_default_zoom", value.toFloat()).apply()

    /** The 3D driving view's tilt (degrees) at street speed; it leans further back by up to 10 degrees on fast roads. */
    const val MAP_TILT_DEFAULT = 50.0
    fun map3dTilt(context: Context): Double =
        sp(context).getFloat("map_3d_tilt", MAP_TILT_DEFAULT.toFloat()).toDouble().coerceIn(0.0, 85.0)
    fun setMap3dTilt(context: Context, value: Double) = sp(context).edit().putFloat("map_3d_tilt", value.toFloat()).apply()

    /** The marker for your position on the map ([com.rfsentinel.app.ui.MarkerArt]): its style, colour and size (1.0 = 56 dp tall). */
    fun markerStyle(context: Context): String = sp(context).getString("map_marker_style", "arrow") ?: "arrow"
    fun markerColor(context: Context): String = sp(context).getString("map_marker_color", "blue") ?: "blue"
    fun markerSize(context: Context): Float = sp(context).getFloat("map_marker_size", 1.0f).coerceIn(0.6f, 2.0f)
    fun setMarker(context: Context, style: String, color: String, size: Float) =
        sp(context).edit().putString("map_marker_style", style).putString("map_marker_color", color).putFloat("map_marker_size", size).apply()

    /** The live map goes back to following you a few seconds after you stop touching it while you drive (as Google Maps does). */
    fun mapAutoRecenter(context: Context): Boolean = bool(context, "map_auto_recenter", true)
    fun setMapAutoRecenter(context: Context, value: Boolean) = setBool(context, "map_auto_recenter", value)
    /** How long after your last touch the map goes back to you, in seconds (one of [RECENTER_CHOICES]). */
    fun mapRecenterSec(context: Context): Int = int(context, "map_recenter_sec", 30).let { if (it in RECENTER_CHOICES) it else 30 }
    fun setMapRecenterSec(context: Context, sec: Int) = setInt(context, "map_recenter_sec", sec)
    val RECENTER_CHOICES = listOf(10, 30, 60, 120)
    /**
     * The most frames a second the maps draw (one of [MAP_FPS_CHOICES]). Fewer keeps a car head unit's CPU cooler: a map
     * following you redraws all the time, and at the screen's full rate it took about a whole core on a BYD DiLink.
     */
    fun mapMaxFps(context: Context): Int = int(context, "map_max_fps", MAP_FPS_DEFAULT).let { if (it in MAP_FPS_CHOICES) it else MAP_FPS_DEFAULT }
    fun setMapMaxFps(context: Context, fps: Int) = setInt(context, "map_max_fps", fps)
    val MAP_FPS_CHOICES = listOf(60, 30, 20, 10)
    /**
     * 3D buildings on the map (Mapbox: also its 3D landmarks and trees). Off by default: they are the heaviest part of each frame
     * of a tilted map, and a car head unit's CPU runs hot drawing them while you drive.
     */
    fun map3dBuildings(context: Context): Boolean = bool(context, "map_3d_buildings", false)
    fun setMap3dBuildings(context: Context, value: Boolean) = setBool(context, "map_3d_buildings", value)
    /** The yellow waves around a camera or report ahead that already warned (every map, Android Auto too). On by default. */
    fun mapRipples(context: Context): Boolean = bool(context, "map_ripples", true)
    fun setMapRipples(context: Context, value: Boolean) = setBool(context, "map_ripples", value)
    const val MAP_FPS_DEFAULT = 30

    /** The speedometer in the corner of the live map: your speed, and the posted limit while it is known. */
    fun mapSpeedometer(context: Context): Boolean = bool(context, "map_speedometer", true)
    fun setMapSpeedometer(context: Context, value: Boolean) = setBool(context, "map_speedometer", value)
    /**
     * The posted limit when you are not navigating: asks the route server about the road you are on every ~12 s
     * while you drive (so it learns where you drive, unlike every other map feature) - off until you turn it on.
     * While guided the limits come with the route either way.
     */
    fun mapSpeedLimitLive(context: Context): Boolean = bool(context, "map_speed_limit_live", false)
    fun setMapSpeedLimitLive(context: Context, value: Boolean) = setBool(context, "map_speed_limit_live", value)
    /** The full screen map with the toolbar, the system bars and the bottom bar hidden (the button on the map). */
    fun mapImmersive(context: Context): Boolean = bool(context, "map_immersive", false)
    fun setMapImmersive(context: Context, value: Boolean) = setBool(context, "map_immersive", value)

    /** The map's provider ("openfreemap", the default, or "mapbox"), Settings > Map. */
    fun mapProvider(context: Context): String? = sp(context).getString("map_provider", null)
    fun setMapProvider(context: Context, value: String) = sp(context).edit().putString("map_provider", value).apply()
}
