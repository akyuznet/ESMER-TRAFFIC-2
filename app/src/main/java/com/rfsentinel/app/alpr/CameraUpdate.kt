package com.rfsentinel.app.alpr

import android.content.Context
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Keeps the built-in camera list ([BundledCameras]) up to date: once a month, when there's a connection, each of
 * its three sources is fetched again - Transport for NSW's speed camera map, the ACT's camera locations and
 * OpenStreetMap's cameras across Australia - and saved over the copy the app reads ([file]). Nothing is fetched at
 * install: the app starts with the lists built into it. A source that fails, or comes back with far fewer cameras
 * than before, keeps the copy there is; the others still update.
 */
object CameraUpdate {

    private const val DIR = "camera_lists"
    const val NSW_FILE = "tfnsw_speed_cameras.csv"
    const val ACT_FILE = "act_cameras.json"
    const val OSM_FILE = "osm_australia.json"

    /** The file Transport for NSW's speed camera map draws from. */
    const val TFNSW_URL = "https://govmapbox-static.prod.cds.transport.nsw.gov.au/safer-roads-map/speed_cameras_data.csv"

    /** The map's server only answers browsers: the request says it is one (nothing else about the phone is sent). */
    private const val BROWSER = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/140.0 Mobile Safari/537.36"
    private const val AGENT = "ESMER-TRAFFIC2 camera list"

    private const val MAX_AGE_MS = 30L * 24 * 3600_000
    /** After a failed try, the soonest the next. */
    private const val RETRY_MS = 6L * 3600_000
    /** A new list with fewer than this share of the cameras of the one it replaces is taken for a broken download. */
    private const val MIN_SHARE = 0.6

    private class Source(val file: String, val asset: String, val fetch: (File) -> Unit, val count: (File, Context) -> Int)

    private val sources = listOf(
        Source(NSW_FILE, BundledCameras.TFNSW_CAMERAS, { get(TFNSW_URL, BROWSER, null, it) }) { f, ctx ->
            val tunnels = runCatching { ctx.assets.open(BundledCameras.TFNSW_TUNNELS).bufferedReader().use { it.readLines() } }.getOrDefault(emptyList())
            f.bufferedReader().use { BundledCameras.nsw(it.readLines(), tunnels).size }
        },
        Source(ACT_FILE, AustraliaCameras.ACT_ASSET, { get(AustraliaCameras.ACT_URL, AGENT, null, it) }) { f, _ ->
            f.bufferedReader().use { AustraliaCameras.act(it).size }
        },
        Source(OSM_FILE, AustraliaCameras.OSM_ASSET, ::overpass) { f, _ ->
            f.bufferedReader().use { AustraliaCameras.osm(it).size }
        }
    )

    @Volatile private var running = false
    @Volatile private var lastAttemptMs = 0L

    fun file(context: Context, name: String) = File(File(context.applicationContext.filesDir, DIR), name)

    /** Refreshes, off the calling thread, the sources whose copy is a month old - when online. */
    fun start(context: Context) {
        val app = context.applicationContext
        val now = System.currentTimeMillis()
        if (running || now - lastAttemptMs < RETRY_MS) return
        val due = sources.filter { s ->
            val f = file(app, s.file)
            // The built-in copy counts as new when the app was installed or updated.
            val since = if (f.isFile) f.lastModified() else installedAt(app)
            now - since > MAX_AGE_MS
        }
        if (due.isEmpty() || !online(app)) return
        running = true
        lastAttemptMs = now
        Thread({
            try {
                var changed = false
                for (s in due) changed = refresh(app, s) || changed
                if (changed) AlprStore.reloadBundled(app)
            } finally {
                running = false
            }
        }, "CameraUpdate").apply { isDaemon = true }.start()
    }

    private fun refresh(context: Context, s: Source): Boolean {
        val f = file(context, s.file)
        val tmp = File(f.parentFile, s.file + ".tmp")
        return try {
            f.parentFile?.mkdirs()
            s.fetch(tmp)
            val fresh = s.count(tmp, context)
            val before = runCatching { if (f.isFile) s.count(f, context) else assetCount(context, s) }.getOrDefault(0)
            if (fresh == 0 || fresh < before * MIN_SHARE) throw IOException("only $fresh cameras (had $before)")
            if (!tmp.renameTo(f)) { f.delete(); if (!tmp.renameTo(f)) throw IOException("could not save") }
            android.util.Log.i(TAG, "${s.file}: $fresh cameras (had $before)")
            true
        } catch (e: Exception) {
            android.util.Log.w(TAG, "${s.file} not updated: ${e.message}")
            tmp.delete()
            false
        }
    }

    private fun assetCount(context: Context, s: Source): Int {
        val tmp = File(context.cacheDir, "camera_asset_count.tmp")
        return try {
            context.assets.open(s.asset).use { input -> tmp.outputStream().use { input.copyTo(it) } }
            s.count(tmp, context)
        } finally {
            tmp.delete()
        }
    }

    /** OpenStreetMap's cameras across Australia ([AustraliaCameras.OSM_QUERY]), from the first Overpass server that answers. */
    private fun overpass(to: File) {
        val body = "data=" + URLEncoder.encode(AustraliaCameras.OSM_QUERY, "UTF-8")
        var last: Exception? = null
        for (endpoint in AlprStore.ENDPOINTS) {
            try {
                get(endpoint, AGENT, body, to)
                // A server that gave up part-way still answers 200: parsing says so (and throws).
                if (to.bufferedReader().use { AustraliaCameras.osm(it) }.isNotEmpty()) return
                last = IOException("no cameras from ${URL(endpoint).host}")
            } catch (e: Exception) {
                last = e
            }
        }
        throw last ?: IOException("no Overpass server")
    }

    private fun get(url: String, agent: String, postBody: String?, to: File) {
        val c = URL(url).openConnection() as HttpURLConnection
        try {
            c.connectTimeout = 20_000
            c.readTimeout = 330_000
            c.setRequestProperty("User-Agent", agent)
            if (postBody != null) {
                c.requestMethod = "POST"
                c.doOutput = true
                c.setRequestProperty("Content-Type", "application/x-www-form-urlencoded")
                c.outputStream.use { it.write(postBody.toByteArray()) }
            }
            if (c.responseCode != 200) throw IOException("HTTP ${c.responseCode} from ${URL(url).host}")
            c.inputStream.use { input -> to.outputStream().use { input.copyTo(it) } }
        } finally {
            c.disconnect()
        }
    }

    private fun installedAt(context: Context): Long = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).lastUpdateTime
    }.getOrDefault(0L)

    private fun online(context: Context): Boolean = runCatching {
        val cm = context.getSystemService(android.net.ConnectivityManager::class.java)
        cm.getNetworkCapabilities(cm.activeNetwork)?.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_VALIDATED) == true
    }.getOrDefault(false)

    private const val TAG = "CameraUpdate"
}
