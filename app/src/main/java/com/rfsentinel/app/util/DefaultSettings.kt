package com.rfsentinel.app.util

import android.content.Context

/**
 * ESMER-TRAFFIC2's out-of-the-box settings: the owner's own set-up (taken from their phone on 1 Dec 2026), written
 * into Settings on first start for every key not already set - so a fresh install works the same straight away, and
 * an existing install keeps whatever was chosen. Left out: short-lived state (where the map was, snoozes), and the
 * first-run setup, which still asks for permissions.
 */
object DefaultSettings {
    private const val PREFS = "rf_sentinel_prefs"
    private const val APPLIED = "esmer_defaults_applied"

    val values: Map<String, Any> = mapOf(
        "alert_sound_style" to 3,
        "alert_threshold" to 50,
        "alert_volume" to "NAVIGATION",
        "app_theme" to "DARK",
        "auto_cameras" to true,
        "auto_record_trace" to false,
        "auto_start_boot" to false,
        "auto_start_open" to true,
        "auto_update_check" to false,
        "camera_radius_km" to 200,
        "cameras_asked" to true,
        "car_auto_record" to false,
        "car_auto_start" to false,
        "car_messages" to true,
        "cat_AIRCRAFT" to false,
        "cat_ALPR" to false,
        "cat_CELL_ANOMALY" to false,
        "cat_GNSS" to false,
        "cat_POLICE_REPORT" to true,
        "cat_RADIO" to false,
        "cell_change_alerts" to false,
        "detector_sound" to true,
        "device_units" to "m",
        "discreet_mode" to false,
        "floating_map" to false,
        "follow_min_meters" to 800,
        "follow_min_minutes" to 10,
        "follower_alerts" to false,
        "fullscreen" to false,
        "gps_tagging_enabled" to false,
        "gps_voice" to true,
        "known_alpr_alerts" to true,
        "map_3d" to true,
        "map_3d_tilt" to 60.0f,
        "map_dark" to true,
        "map_default_zoom" to 16.5f,
        "map_filter" to "ALL",
        "map_heading_up" to true,
        "map_marker_color" to "blue",
        "map_marker_size" to 1.0f,
        "map_marker_style" to "navigation",
        "map_provider" to "mapbox",
        "map_recenter_sec" to 30,
        "map_speed_limit_live" to true,
        "nav_avoid_ferries" to false,
        "nav_avoid_highways" to false,
        "nav_avoid_plate_readers" to false,
        "nav_avoid_speed_cameras" to false,
        "nav_avoid_tolls" to true,
        "over_speed_alerts" to true,
        "over_speed_delta_kmh" to 1,
        "over_speed_min_kmh" to 35,
        "retention_days" to 90,
        "scan_intro" to false,
        "screen_mode" to "ALWAYS_ON",
        "sdr_sweep" to false,
        "short_voice" to true,
        "show_known_alpr" to true,
        "snooze_minutes" to 30,
        "sound_enabled" to true,
        "speed_camera_alerts" to true,
        "startup_sweep" to false,
        "threat_bubble" to false,
        "update_check_asked" to true,
        "update_prereleases" to false,
        "vibrate_enabled" to true,
        "visual_gnss" to true,
        "voice_boost_db" to 3,
        "voice_enabled" to true,
        "voice_name" to "en-au-x-aub-network",
        "voice_pitch" to 0.85f,
        "voice_rate" to 1.0f,
        "waze_accepted" to true,
        "waze_ahead_only" to true,
        "waze_alert_m" to 500,
        "waze_backend" to "direct",
        "waze_direct_accepted" to true,
        "waze_fast_alert_m" to 1500,
        "waze_hide_off_way" to false,
        "waze_interval_direct_s" to 60,
        "waze_level_ACCIDENT" to 0,
        "waze_level_HAZARD" to 1,
        "waze_level_JAM" to 2,
        "waze_level_POLICE" to 0,
        "waze_level_ROAD_CLOSED" to 1,
        "waze_types" to setOf("JAM", "ACCIDENT", "HAZARD", "POLICE", "ROAD_CLOSED"),
    )

    /** Once per install, before anything reads Settings: fills in every default not already set. */
    fun apply(context: Context) {
        val sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (sp.getBoolean(APPLIED, false)) return
        val e = sp.edit()
        for ((k, v) in values) {
            if (sp.contains(k)) continue
            @Suppress("UNCHECKED_CAST")
            when (v) {
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is String -> e.putString(k, v)
                is Set<*> -> e.putStringSet(k, v as Set<String>)
            }
        }
        e.putBoolean(APPLIED, true).commit()
    }
}
