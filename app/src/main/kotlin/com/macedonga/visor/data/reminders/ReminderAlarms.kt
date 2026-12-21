package com.macedonga.visor.data.reminders

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.R
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.domain.model.assistant.Reminder
import com.macedonga.visor.domain.model.setup.Destination
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/**
 * The phone's own ring for a reminder, as Meta's app has it: an alarm at its time, exact when Android allows it, and a
 * notification with a Done button. The alarm goes to [RECEIVER], which asks [DefaultReminderRepository.rang] before it shows anything.
 */
@Singleton
class ReminderAlarms @Inject constructor(
    @ApplicationContext private val context: Context,
    private val components: AppComponents,
) : ReminderBell {
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val notifications = context.getSystemService(NotificationManager::class.java)

    override fun schedule(r: Reminder) {
        val at = r.at ?: return
        val ring = intent(ACTION_RING, r.id)
        if (alarms.canScheduleExactAlarms()) alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, ring)
        else alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, ring)
    }

    override fun exact(): Boolean = alarms.canScheduleExactAlarms()

    override fun cancel(id: String) {
        alarms.cancel(intent(ACTION_RING, id))
        notifications.cancel(TAG, id.hashCode())
    }

    fun show(r: Reminder) {
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.reminders_channel), NotificationManager.IMPORTANCE_HIGH),
        )
        val open = PendingIntent.getActivity(
            context, r.id.hashCode(), components.screen(Destination.REMINDERS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val done = Notification.Action.Builder(null, context.getString(R.string.reminders_done), intent(ACTION_DONE, r.id)).build()
        val n = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(r.title)
            .setContentText(context.getString(R.string.reminders_notification))
            .setCategory(Notification.CATEGORY_REMINDER)
            .setContentIntent(open)
            .addAction(done)
            .setAutoCancel(true)
            .build()
        notifications.notify(TAG, r.id.hashCode(), n)
    }

    private fun intent(action: String, id: String): PendingIntent = PendingIntent.getBroadcast(
        context, id.hashCode(),
        Intent(action).setClassName(context, RECEIVER).putExtra(EXTRA_ID, id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    companion object {
        const val ACTION_RING = "com.macedonga.visor.action.REMINDER_RING"
        const val ACTION_DONE = "com.macedonga.visor.action.REMINDER_DONE"
        const val EXTRA_ID = "id"
        // The class name only: data does not reach into entry.
        const val RECEIVER = "com.macedonga.visor.entry.ReminderReceiver"
        private const val CHANNEL = "reminders"
        private const val TAG = "reminder"
    }
}
