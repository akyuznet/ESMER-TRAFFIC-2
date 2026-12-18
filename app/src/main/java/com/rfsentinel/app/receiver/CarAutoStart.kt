package com.rfsentinel.app.receiver

import android.content.Context
import android.util.Log
import com.rfsentinel.app.service.ScanForegroundService
import com.rfsentinel.app.util.Permissions
import com.rfsentinel.app.util.Prefs

/**
 * Starts scanning when the phone connects to Android Auto and stops it when you leave - but only if
 * it was started this way, so a scan you started yourself is never cut off.
 */
object CarAutoStart {

    private const val TAG = "CarAutoStart"

    fun onCarConnected(context: Context, why: String) {
        if (!Prefs.carAutoStart(context)) return
        if (Permissions.missingRequired(context).isNotEmpty()) return
        try {
            if (!ScanForegroundService.isRunning) {
                ScanForegroundService.start(context)
                Prefs.setStartedByCar(context, true)
                Log.i(TAG, "Scanning started: $why")
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not start scanning ($why)", e)
        }
    }

    fun onCarDisconnected(context: Context, why: String) {
        if (!Prefs.startedByCar(context)) return
        Prefs.setStartedByCar(context, false)
        if (ScanForegroundService.isRunning) {
            ScanForegroundService.stop(context)
            Log.i(TAG, "Scanning stopped: $why")
        }
    }
}
