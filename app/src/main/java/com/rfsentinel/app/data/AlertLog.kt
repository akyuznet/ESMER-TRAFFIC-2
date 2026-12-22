package com.rfsentinel.app.data

import android.content.Context
import com.rfsentinel.app.detect.Category
import com.rfsentinel.app.detect.Hit
import com.rfsentinel.app.detect.Tier

/**
 * The alerts ESMER TRAFFIC raised recently (known cameras, Waze reports, cell warnings), newest first, for Android
 * Auto's Recent alerts. In memory only: nothing is saved, so the list starts empty each time the app starts. (Older
 * versions saved it; that copy is deleted the first time the list is used.)
 */
object AlertLog {

    data class Entry(
        /** What it is about: "alpr:<osm id>" / "cell:<key>" for map alerts. */
        val key: String,
        /** Set only by alerts logged by older versions (a device's MAC). */
        val mac: String?,
        val label: String,
        val category: String,
        val tier: String,
        val confidence: Int,
        val evidence: String,
        val rssi: Int?,
        val time: Long,
        val following: Boolean = false,
        /** Where it is (a camera) or where your phone was when it alerted. */
        val lat: Double? = null,
        val lon: Double? = null
    ) {
        val categoryEnum: Category? get() = runCatching { Category.valueOf(category) }.getOrNull()
        val tierEnum: Tier? get() = runCatching { Tier.valueOf(tier) }.getOrNull()
    }

    /** The preferences file older versions kept the list in. */
    private const val OLD_PREFS = "alert_log"
    const val MAX = 40

    private val entries = ArrayList<Entry>()
    private var oldCopyGone = false

    /** Tests: start empty. */
    @Synchronized
    fun resetForTest() { entries.clear() }

    /** Deletes the list older versions saved, once. */
    private fun dropOldCopy(context: Context?) {
        if (oldCopyGone || context == null) return
        oldCopyGone = true
        runCatching { context.applicationContext.deleteSharedPreferences(OLD_PREFS) }
    }

    @Synchronized
    fun add(
        context: Context, key: String, mac: String?, hit: Hit, rssi: Int?, following: Boolean,
        lat: Double?, lon: Double?, now: Long = System.currentTimeMillis()
    ) {
        dropOldCopy(context)
        // The same thing alerting again replaces its older entry (newest on top).
        entries.removeAll { it.key == key }
        entries.add(0, Entry(key, mac, hit.label, hit.category.name, hit.tier.name, hit.confidence, hit.evidence,
            rssi, now, following, lat, lon))
        while (entries.size > MAX) entries.removeAt(entries.size - 1)
    }

    @Synchronized
    fun recent(context: Context?): List<Entry> {
        dropOldCopy(context)
        return entries.toList()
    }
}
