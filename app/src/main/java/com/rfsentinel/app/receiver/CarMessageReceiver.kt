package com.rfsentinel.app.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.RemoteInput
import com.rfsentinel.app.util.CarMessages

/**
 * Android Auto's actions on the alert conversation ([CarMessages]): "mark as read"
 * clears it; a spoken reply of "mute" snoozes alerts (the length set under Alerts).
 */
class CarMessageReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext
        when (intent.action) {
            ACTION_MARK_READ -> CarMessages.clear(app)
            ACTION_REPLY -> {
                val reply = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(KEY_REPLY)?.toString()
                CarMessages.clear(app)
                when (CarMessages.command(reply)) {
                    CarMessages.Command.MUTE -> {
                        AlertActionReceiver.snooze(app)
                        CarMessages.post(app, "Alerts muted for ${com.rfsentinel.app.util.Prefs.snoozeMinutes(app)} minutes.")
                    }
                    CarMessages.Command.NONE -> Unit
                }
            }
        }
    }

    companion object {
        const val ACTION_REPLY = "com.rfsentinel.app.action.CAR_MESSAGE_REPLY"
        const val ACTION_MARK_READ = "com.rfsentinel.app.action.CAR_MESSAGE_READ"
        const val KEY_REPLY = "reply"
    }
}
