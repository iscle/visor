package com.macedonga.visor.entry

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.macedonga.visor.data.reminders.ReminderAlarms
import com.macedonga.visor.data.reminders.Reminders
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** A reminder's alarm and its Done button; after a restart of the phone, building [Reminders] sets the alarms again. */
@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {

    @Inject lateinit var reminders: Reminders

    @Inject lateinit var alarms: ReminderAlarms

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ReminderAlarms.EXTRA_ID)
        when (intent.action) {
            ReminderAlarms.ACTION_RING -> id?.let(reminders::rang)?.let(alarms::show)
            ReminderAlarms.ACTION_DONE -> id?.let {
                reminders.setDone(it, true)
                alarms.cancel(it)
            }
        }
    }
}
