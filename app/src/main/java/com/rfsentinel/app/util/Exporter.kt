package com.rfsentinel.app.util

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Shares files the app writes (logs, recordings, a P25 call list): written to the app cache, they leave the phone
 * only through the share sheet the user picks.
 */
object Exporter {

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
