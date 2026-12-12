package com.rfsentinel.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.FileProvider
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.gson.GsonBuilder
import com.rfsentinel.app.data.AppDatabase
import com.rfsentinel.app.data.DetectionEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Exports the match log (CSV with every field, JSON, GPX / KML of GPS-tagged matches for any
 * maps app) and recorded traces. Files go to the app cache and leave the phone only through
 * the share sheet the user picks.
 */
object Exporter {

    private val MATCH_FORMATS = listOf("csv", "json", "gpx", "kml")

    private val FORMAT_LABELS = mapOf(
        "csv" to "CSV - spreadsheet (Excel, Sheets)",
        "json" to "JSON - full detail, for tools and scripts",
        "kml" to "KML - map (Google Earth / My Maps)",
        "gpx" to "GPX - map / GPS apps"
    )

    /** The match log: pick a format. */
    fun showExportMenu(activity: AppCompatActivity) {
        MaterialAlertDialogBuilder(activity)
            .setTitle("Export match log")
            .setItems(MATCH_FORMATS.map { FORMAT_LABELS.getValue(it) }.toTypedArray()) { _, which -> exportLog(activity, MATCH_FORMATS[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /**
     * Runs an export; a failure (out of memory on a huge history, a full disk) says so instead of
     * taking the app down with it.
     */
    private fun launchExport(activity: AppCompatActivity, block: suspend () -> Unit) {
        activity.lifecycleScope.launch {
            try {
                block()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Throwable) {
                android.util.Log.w("Exporter", "export failed", e)
                toast(activity, if (e is OutOfMemoryError) "Export failed: not enough memory for this much data"
                    else "Export failed: ${e.message ?: e.javaClass.simpleName}")
            }
        }
    }

    /** Export one recorded trace: pick a format. */
    fun showTripExport(activity: AppCompatActivity, tripId: Long) {
        val formats = listOf("gpx", "kml", "geojson", "sdr")
        val labels = arrayOf(
            "GPX - track (GPS / map apps)",
            "KML - Google Earth / My Maps",
            "GeoJSON - web maps, QGIS",
            "CSV - SDR activity with time and position (spreadsheet)"
        )
        MaterialAlertDialogBuilder(activity)
            .setTitle("Export trace")
            .setItems(labels) { _, which -> exportTrip(activity, tripId, formats[which]) }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun exportTrip(activity: AppCompatActivity, tripId: Long, format: String) {
        launchExport(activity) {
            // Make sure the latest buffered points are on disk before reading.
            if (com.rfsentinel.app.service.TripRecorder.activeTripId == tripId) {
                runCatching { com.rfsentinel.app.service.TripRecorder.flush(activity) }
            }
            val dao = AppDatabase.getInstance(activity).tripDao()
            val trip = dao.get(tripId) ?: run { toast(activity, "Trace not found"); return@launchExport }
            val safeName = trip.name.replace(Regex("[^A-Za-z0-9_-]+"), "_").trim('_').take(40)
            if (format == "sdr") {
                val text = withContext(Dispatchers.IO) { com.rfsentinel.app.service.SdrTrack.read(tripId) }
                    ?: run { toast(activity, "No SDR activity on this trace: plug in the hardware and scan while it records"); return@launchExport }
                share(activity, "rf_sentinel_sdr_${safeName}.csv", text, "text/csv", "Export SDR activity")
                return@launchExport
            }
            val points = dao.points(tripId)
            if (points.isEmpty()) { toast(activity, "This trace has no GPS points yet"); return@launchExport }
            val (text, mime, ext) = withContext(Dispatchers.Default) {
                when (format) {
                    "gpx" -> Triple(TripExport.gpx(trip, points), "application/gpx+xml", "gpx")
                    "kml" -> Triple(TripExport.kml(trip, points), "application/vnd.google-earth.kml+xml", "kml")
                    else -> Triple(TripExport.geoJson(trip, points), "application/geo+json", "geojson")
                }
            }
            share(activity, "rf_sentinel_trace_${safeName}.$ext", text, mime, "Export trace")
        }
    }

    private fun exportLog(activity: AppCompatActivity, format: String) {
        launchExport(activity) {
            val rows = AppDatabase.getInstance(activity).detectionDao().allForExport()
            val usable = if (format == "csv" || format == "json") rows else rows.filter { it.latitude != null && it.longitude != null }
            if (usable.isEmpty()) {
                toast(
                    activity,
                    if (format == "csv" || format == "json") "No matches logged yet"
                    else "No GPS-tagged matches yet - turn on GPS tagging in Settings"
                )
                return@launchExport
            }
            val text = when (format) {
                "gpx" -> gpx(usable)
                "kml" -> kml(usable)
                "json" -> GsonBuilder().setPrettyPrinting().serializeNulls().create().toJson(usable)
                else -> csv(usable)
            }
            val mime = when (format) {
                "gpx" -> "application/gpx+xml"
                "kml" -> "application/vnd.google-earth.kml+xml"
                "json" -> "application/json"
                else -> "text/csv"
            }
            share(activity, "rf_sentinel_matches_${stamp()}.$format", text, mime, "Export matches")
        }
    }

    fun csv(rows: List<DetectionEntity>): String {
        val sb = StringBuilder("timestamp,mac,label,category,confidence,source,rssi,vendor,device_name,evidence,latitude,longitude\n")
        rows.forEach { r ->
            sb.append(ExportText.local(r.timestamp)).append(',')
                .append(r.mac).append(',')
                .append(q(r.label)).append(',')
                .append(r.category).append(',')
                .append(r.confidence).append(',')
                .append(q(r.source)).append(',')
                .append(r.rssi).append(',')
                .append(q(r.vendor)).append(',')
                .append(q(r.deviceName)).append(',')
                .append(q(r.evidence)).append(',')
                .append(r.latitude ?: "").append(',')
                .append(r.longitude ?: "").append('\n')
        }
        return sb.toString()
    }

    private fun q(s: String?): String = ExportText.csv(s)

    fun gpx(rows: List<DetectionEntity>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"ESMER TRAFFIC\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        rows.forEach { r ->
            sb.append(String.format(Locale.US, "  <wpt lat=\"%.7f\" lon=\"%.7f\">\n", r.latitude, r.longitude))
            sb.append("    <time>").append(ExportText.iso(r.timestamp)).append("</time>\n")
            sb.append("    <name>").append(x(r.label)).append("</name>\n")
            sb.append("    <desc>").append(x("${r.category} ${r.confidence}% - ${r.mac} - ${r.rssi} dBm - ${r.evidence}")).append("</desc>\n")
            sb.append("    <type>").append(x(r.category)).append("</type>\n")
            sb.append("  </wpt>\n")
        }
        sb.append("</gpx>\n")
        return sb.toString()
    }

    fun kml(rows: List<DetectionEntity>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<kml xmlns=\"http://www.opengis.net/kml/2.2\">\n<Document>\n")
        sb.append("  <name>ESMER TRAFFIC matches</name>\n")
        rows.forEach { r ->
            sb.append("  <Placemark>\n")
            sb.append("    <name>").append(x(r.label)).append("</name>\n")
            sb.append("    <description>").append(x("${ExportText.local(r.timestamp)} - ${r.category} ${r.confidence}% - ${r.mac} - ${r.rssi} dBm")).append("</description>\n")
            sb.append(String.format(Locale.US, "    <Point><coordinates>%.7f,%.7f,0</coordinates></Point>\n", r.longitude, r.latitude))
            sb.append("  </Placemark>\n")
        }
        sb.append("</Document>\n</kml>\n")
        return sb.toString()
    }

    private fun x(s: String): String = ExportText.xml(s)

    internal fun stamp() = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())

    /**
     * cache/exports, where every export and log file to share is written, emptied of files older than a day: once
     * shared they aren't needed, and a full export holds all the app's data.
     */
    internal fun exportsDir(context: Context): File = File(context.cacheDir, "exports").apply {
        mkdirs()
        val dayAgo = System.currentTimeMillis() - 24 * 3_600_000L
        listFiles()?.forEach { if (it.lastModified() < dayAgo) it.delete() }
    }

    internal suspend fun share(context: Context, fileName: String, content: String, mime: String, title: String) =
        shareWritten(context, fileName, mime, title) { it.write(content) }

    /** Writes the export file with [write] (on a background thread), then offers it in the share sheet. */
    internal suspend fun shareWritten(context: Context, fileName: String, mime: String, title: String,
                                      write: suspend (java.io.Writer) -> Unit) {
        val uri: Uri? = withContext(Dispatchers.IO) {
            val file = File(exportsDir(context), fileName)
            try {
                file.bufferedWriter().use { write(it) }
                FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            } catch (e: Exception) {
                file.delete()
                null
            } catch (e: OutOfMemoryError) {
                file.delete() // no half-written file left behind
                throw e
            }
        }
        if (uri == null) {
            toast(context, "Export failed")
            return
        }
        val intent = Intent(Intent.ACTION_SEND).apply {
            type = mime
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        context.startActivity(Intent.createChooser(intent, title))
    }

    /** Offers saved [files] (in a FileProvider path) in the share sheet. */
    internal fun shareFiles(context: Context, files: List<File>, mime: String, subject: String, title: String) {
        val uris = ArrayList(files.mapNotNull {
            runCatching { FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", it) }.getOrNull()
        })
        if (uris.isEmpty()) { toast(context, "Nothing to share"); return }
        context.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND_MULTIPLE).setType(mime)
            .putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            .putExtra(Intent.EXTRA_SUBJECT, subject)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), title))
    }

    private fun toast(context: Context, msg: String) = Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
}
