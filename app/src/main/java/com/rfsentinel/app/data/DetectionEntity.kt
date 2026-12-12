package com.rfsentinel.app.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** One logged match (a camera, a Waze report, an aircraft, a radio or cell warning). Default values match MIGRATION_1_2. */
@Entity(tableName = "detections", indices = [Index("timestamp"), Index("mac")])
data class DetectionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val mac: String,
    val label: String,
    val source: String, // what logged it, e.g. "ONLINE" ("BLE" / "WIFI" in older rows)
    val rssi: Int,
    val timestamp: Long,
    val latitude: Double? = null,
    val longitude: Double? = null,
    /** A detect.Category name. */
    @ColumnInfo(defaultValue = "CUSTOM") val category: String = "CUSTOM",
    @ColumnInfo(defaultValue = "0") val confidence: Int = 0,
    @ColumnInfo(defaultValue = "") val evidence: String = "",
    val vendor: String? = null,
    val deviceName: String? = null,
    /** The radio side in words ("5 GHz · channel 36 · WPA2"), from v2.30. Kept for older matches; new ones leave it empty. */
    val radio: String? = null,
    /** Which radio heard it ("USB WiFi", "ESP32", "Bluetooth", "via Pixel 7"), from v2.34. Kept for older matches; new ones leave it empty. */
    val heardBy: String? = null
)
