package com.rfsentinel.app.util

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.util.Log
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * One piece of hardware's log, for testers to export from Settings › RTL-SDR radio: recent lines in memory and
 * files/[file] (the previous one kept as [file].1), so it survives a restart. Privacy-safe lines only: no nearby
 * device's address or name.
 */
class HwLog(val title: String, val file: String, private val maxBytes: Long = 1_000_000L) {
    private val lines = ArrayDeque<String>()
    /** Each line as it is logged (the SDR's go into traces and snapshots with time and position: [com.rfsentinel.app.service.SdrTrack]). */
    @Volatile var onLine: ((String) -> Unit)? = null

    fun log(line: String) {
        Log.d("HwLog", "$title: $line")
        synchronized(lines) {
            val now = Date()
            lines.addLast(SimpleDateFormat("HH:mm:ss", Locale.US).format(now) + "  " + line)
            while (lines.size > 300) lines.removeFirst()
            dir?.let { File(it, file) }?.let { f ->
                runCatching {
                    if (f.length() > maxBytes) { val old = File(f.path + ".1"); old.delete(); f.renameTo(old) }
                    f.appendText(SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(now) + "  " + line + "\n")
                }
            }
        }
        onLine?.let { runCatching { it(line) } }
    }

    /** The lines in memory (this run only). */
    fun text(): String = synchronized(lines) { lines.joinToString("\n") }

    /** Whether there is anything to export. */
    fun isEmpty(context: Context): Boolean = synchronized(lines) { lines.isEmpty() } && files(context).isEmpty()

    private fun files(context: Context) =
        listOf(File(context.filesDir, "$file.1"), File(context.filesDir, file)).filter { it.exists() && it.length() > 0 }

    /** The text file to send: app, phone, [status], [extra] (the USB devices plugged in, say) and the log, oldest first. */
    fun report(context: Context, status: String, extra: String? = null): String {
        val sb = StringBuilder()
        sb.append("ESMER TRAFFIC - $title log\n")
        sb.append("App ${com.rfsentinel.app.BuildConfig.VERSION_NAME} (${com.rfsentinel.app.BuildConfig.VERSION_CODE})")
            .append(if (com.rfsentinel.app.BuildConfig.DEBUG) " debug\n" else "\n")
        sb.append("Phone ${android.os.Build.MANUFACTURER} ${android.os.Build.MODEL}, Android ${android.os.Build.VERSION.RELEASE} (API ${android.os.Build.VERSION.SDK_INT})\n")
        sb.append("Exported ${SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(Date())}\n")
        sb.append("Status: ${status.ifBlank { "not running" }}\n\n")
        if (extra != null) sb.append(extra).append('\n')
        sb.append("Log, oldest first:\n")
        val files = files(context)
        if (files.isEmpty()) sb.append(text().ifBlank { "(empty - connect it and start a scan first)" }).append('\n')
        else synchronized(lines) { files.forEach { f -> sb.append(runCatching { f.readText() }.getOrDefault("")) } }
        return sb.toString()
    }

    companion object {
        @Volatile private var dir: File? = null

        /** Where the log files go; set when the app starts. */
        fun init(context: Context) { dir = context.applicationContext.filesDir }

        /** An error for a log: its type, message and where it happened. */
        fun describe(e: Throwable): String =
            "${e.javaClass.simpleName}: ${e.message}" + (e.stackTrace.firstOrNull()?.let { " (${it.fileName}:${it.lineNumber})" } ?: "")
    }
}

/** Each piece of hardware's own log. */
object HwLogs {
    val sdr = HwLog("RTL-SDR / HackRF", "sdr.log")
    val all = listOf(sdr)

    /** [log]'s hardware status now, for its report. */
    fun status(log: HwLog): String = when (log) {
        sdr -> com.rfsentinel.app.sdr.SdrRadio.status
        else -> ""
    }

    /** [log] as Settings › Export the RTL-SDR log sends it, and adb reads it ([LogProvider]). */
    fun report(context: Context, log: HwLog): String =
        log.report(context, status(log), if (log == sdr) usbDevices(context) else null)

    /** The USB devices plugged in now, for a hardware log's export. No nearby devices' addresses or network names. */
    private fun usbDevices(context: Context): String {
        val mgr = context.applicationContext.getSystemService(UsbManager::class.java)
        val devices = runCatching { mgr?.deviceList?.values?.toList() }.getOrNull().orEmpty()
        val sb = StringBuilder("USB devices plugged in now:\n")
        if (devices.isEmpty()) sb.append("  none\n")
        for (d in devices) sb.append(describe(mgr, d))
        return sb.toString()
    }

    private fun describe(mgr: UsbManager?, d: UsbDevice): String {
        val sb = StringBuilder()
        val what = if (com.rfsentinel.app.sdr.RtlSdr.isRtlSdr(d.vendorId, d.productId)) "RTL-SDR (radio activity detector)"
            else if (com.rfsentinel.app.sdr.HackRf.isHackRf(d.vendorId, d.productId)) "HackRF (radio activity detector, receive only)"
            else "not a supported radio"
        val allowed = runCatching { mgr?.hasPermission(d) }.getOrNull() == true
        // Names are only readable once USB access is allowed.
        val name = listOfNotNull(runCatching { d.manufacturerName }.getOrNull(), runCatching { d.productName }.getOrNull())
            .joinToString(" ").ifBlank { "(name shown once USB access is allowed)" }
        sb.append("  %04x:%04x %s - %s - USB access %s\n".format(d.vendorId, d.productId, name, what,
            if (allowed) "allowed" else "not allowed yet"))
        for (i in 0 until d.interfaceCount) {
            val intf = d.getInterface(i)
            val eps = (0 until intf.endpointCount).joinToString(", ") { e ->
                val ep = intf.getEndpoint(e)
                val type = when (ep.type) { 0 -> "control"; 1 -> "iso"; 2 -> "bulk"; else -> "interrupt" }
                val dir = if (ep.direction == android.hardware.usb.UsbConstants.USB_DIR_IN) "in" else "out"
                "0x%02x %s %s %d".format(ep.address, type, dir, ep.maxPacketSize)
            }
            sb.append("    interface %d class %02x/%02x: %s\n".format(i, intf.interfaceClass, intf.interfaceSubclass, eps.ifBlank { "no endpoints" }))
        }
        return sb.toString()
    }
}
