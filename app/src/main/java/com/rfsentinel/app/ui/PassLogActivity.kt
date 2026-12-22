package com.rfsentinel.app.ui

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.rfsentinel.app.data.AppDatabase
import com.rfsentinel.app.data.PassLog
import com.rfsentinel.app.data.PassedAlertEntity
import com.rfsentinel.app.databinding.ActivityLogBinding
import com.rfsentinel.app.nav.SpeedLimits
import com.rfsentinel.app.settings.SettingsActivity
import com.rfsentinel.app.util.Prefs
import com.rfsentinel.app.util.Units
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * Menu › Passed alerts log: each speed camera, red-light camera and Waze police or mobile speed camera report you drove
 * past ([PassLog]), newest first, with the limit, your speed and how far over or under it you were. Tap one to see
 * it on the map. Clear log deletes them all (after asking). Everything stays on this phone.
 */
class PassLogActivity : AppCompatActivity() {

    private lateinit var binding: ActivityLogBinding
    private var rows: List<PassedAlertEntity> = emptyList()
    private lateinit var status: TextView
    private lateinit var clear: MaterialButton

    private val adapter = DetectionRows({ rows }, { it.id }) { r ->
        val t = text(r, Units.imperial)
        labelText.text = t.title
        labelText.setTextColor(if (t.over) OVER else macText.currentTextColor)
        macText.text = t.detail
        metaText.text = listOfNotNull(
            DateUtils.formatDateTime(root.context, r.time,
                DateUtils.FORMAT_SHOW_DATE or DateUtils.FORMAT_SHOW_TIME or DateUtils.FORMAT_ABBREV_MONTH),
            r.road?.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
        root.setOnClickListener { openOnMap(r) }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = logScreen("Passed alerts log", adapter)
        // No search or filters here: the list is short, newest first.
        binding.searchLayout.visibility = View.GONE
        (binding.filterChips.parent as? View)?.visibility = View.GONE
        val dp = resources.displayMetrics.density
        status = TextView(this).apply {
            textSize = 13f
            setTextColor(binding.emptyText.currentTextColor)
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        clear = MaterialButton(this, null, android.R.attr.borderlessButtonStyle).apply {
            text = "Clear log"
            setOnClickListener { confirmClear() }
        }
        binding.root.addView(status, 0)
        binding.root.addView(clear, 1, android.widget.LinearLayout.LayoutParams(
            android.widget.LinearLayout.LayoutParams.WRAP_CONTENT, android.widget.LinearLayout.LayoutParams.WRAP_CONTENT))
        val app = applicationContext
        lifecycleScope.launch { PassLog.prune(app) }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                AppDatabase.getInstance(app).passedAlertDao().newestFirst().collect { show(it) }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        show(rows) // the switch may have changed in Settings
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    @android.annotation.SuppressLint("NotifyDataSetChanged")
    private fun show(list: List<PassedAlertEntity>) {
        rows = list
        adapter.notifyDataSetChanged()
        val on = Prefs.passLog(this)
        val keep = Prefs.passLogKeepDays(this)
        val kept = if (keep <= 0) "Records are kept until you clear them."
            else "Records are kept for ${Prefs.PASS_LOG_KEEP_LABELS[Prefs.PASS_LOG_KEEP_CHOICES.indexOf(keep)]}."
        status.text = if (on) "${count(list.size)} · $kept" else "Logging is off: tap to turn it on in Settings › Passed alerts log."
        status.setOnClickListener(if (on) null else View.OnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java)
                .putExtra(SettingsActivity.EXTRA_SECTION, SettingsActivity.SECTION_PASS_LOG))
        })
        status.isClickable = !on
        binding.emptyText.text = if (on) "Nothing passed yet. A record is saved each time you drive past a speed camera, " +
            "a red-light camera or a Waze police or mobile speed camera report you were warned about."
            else "No records. Logging is off."
        binding.emptyText.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        clear.isEnabled = list.isNotEmpty()
    }

    private fun confirmClear() {
        MaterialAlertDialogBuilder(this)
            .setTitle("Clear the passed alerts log?")
            .setMessage("Deletes every record on this phone. This can't be undone.")
            .setPositiveButton("Clear") { _, _ ->
                val app = applicationContext
                lifecycleScope.launch { AppDatabase.getInstance(app).passedAlertDao().clearAll() }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** A Waze report: its details while it's still current (else the map says it's gone); a camera: centred on it. */
    private fun openOnMap(r: PassedAlertEntity) {
        val intent = if (r.spotKey.startsWith("waze:")) MapActivity.onlineIntent(this, r.spotKey, r.lat, r.lon) else null
        startActivity(intent ?: Intent(this, MapActivity::class.java)
            .putExtra(MapActivity.EXTRA_CENTER_LAT, r.lat)
            .putExtra(MapActivity.EXTRA_CENTER_LON, r.lon))
    }

    /** What a row says: [title] (the type and how far over or under), [detail] (limit and speed); [over] above the limit. */
    data class Text(val title: String, val detail: String, val over: Boolean)

    companion object {
        private val OVER = 0xFFD0503C.toInt()

        private fun count(n: Int) = if (n == 1) "1 record" else "$n records"

        /**
         * A record in the app's units ([miles]: mph, the limit as its sign shows it, as the speedometer does):
         * "Speed camera · 7 km/h over" / "Limit 60 km/h (road) · you 67 km/h".
         */
        fun text(r: PassedAlertEntity, miles: Boolean): Text {
            val type = PassLog.Type.parse(r.type)?.label ?: r.type
            val unit = if (miles) "mph" else "km/h"
            val limit = r.limitKmh?.takeIf { it > 0 }?.let { SpeedLimits.shown(it, miles) }
            val speed = r.speedKmh?.let { if (miles) (it / 1.609344f).roundToInt() else it.roundToInt() }
            val by = if (limit != null && speed != null) speed - limit else null
            val verdict = when {
                by == null -> null
                by > 0 -> "$by $unit over"
                by < 0 -> "${abs(by)} $unit under"
                else -> "at the limit"
            }
            val source = when (PassLog.LimitSource.parse(r.limitSource)) {
                PassLog.LimitSource.CAMERA -> "camera"
                PassLog.LimitSource.ROAD -> "road"
                PassLog.LimitSource.SCHOOL_ZONE -> "school zone"
                PassLog.LimitSource.HELD -> "road, held"
                null -> null
            }
            val limitText = if (limit == null) "Limit not known" else "Limit $limit $unit" + (source?.let { " ($it)" } ?: "")
            val speedText = if (speed == null) "speed not known" else "you $speed $unit"
            return Text(listOfNotNull(type, verdict).joinToString(" · "), "$limitText · $speedText", by != null && by > 0)
        }
    }
}
