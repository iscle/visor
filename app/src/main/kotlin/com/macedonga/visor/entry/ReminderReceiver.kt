package com.macedonga.visor.entry

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.macedonga.visor.data.reminders.DefaultReminderRepository
import com.macedonga.visor.data.reminders.ReminderAlarms
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/**
 * A reminder's alarm and its Done button. After a restart of the phone, building [DefaultReminderRepository] sets the alarms again;
 * when exact alarms are allowed, they are set again on the minute.
 */
@AndroidEntryPoint
class ReminderReceiver : BroadcastReceiver() {

    @Inject lateinit var reminders: DefaultReminderRepository

    @Inject lateinit var alarms: ReminderAlarms

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getStringExtra(ReminderAlarms.EXTRA_ID)
        when (intent.action) {
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED -> reminders.ring()
            ReminderAlarms.ACTION_RING -> id?.let(reminders::rang)?.let(alarms::show)
            ReminderAlarms.ACTION_DONE -> id?.let {
                reminders.setDone(it, true)
                alarms.cancel(it)
            }
        }
    }
}
