package com.macedonga.visor.entry

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.view.View
import android.widget.RemoteViews
import androidx.annotation.StringRes
import com.macedonga.visor.MainActivity
import com.macedonga.visor.R
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.outside.WidgetSnapshot
import com.macedonga.visor.domain.model.glasses.Diagnosis
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.media.BroadcastPhase
import com.macedonga.visor.domain.model.media.LivePhase
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.presentation.home.words
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged

/** The ongoing notification: the connection, or the Live while it runs. */
class SessionNotification(private val context: Context) {
    /** Before the glasses have said anything. */
    fun searching(): Notification = notification(Status(context.getString(R.string.mood_searching), null, false, null, null))

    fun of(shown: Shown): Notification = when (shown) {
        is Status -> notification(shown)
        is LiveNow -> liveNotification(shown)
    }

    /** What the ongoing notification shows: the connection, or the Live while it runs. */
    sealed interface Shown

    /** What the Live is doing, for the notification. */
    data class LiveNow(@StringRes val label: Int, val since: Long, val badge: String) : Shown

    fun liveNow(live: DefaultLiveRepository) = combine(live.status, live.since, live.outputs.recording, live.outputs.broadcast.state) { status, since, recording, broadcast ->
        when {
            status.phase == LivePhase.IDLE || status.phase == LivePhase.FAILED -> null
            recording != null -> LiveNow(R.string.live_notification_recording, recording.since, context.getString(R.string.live_rec))
            broadcast.phase == BroadcastPhase.LIVE -> LiveNow(R.string.live_notification_on_air, broadcast.since, context.getString(R.string.live_on_air))
            else -> LiveNow(R.string.live_notification_watching, since, context.getString(R.string.live_badge))
        }
    }.distinctUntilChanged()

    /** While the Live runs: what it is doing, how long for, a way back to it and one to stop it. On Android 16 a Live Update. */
    private fun liveNotification(now: LiveNow): Notification {
        val open = MainActivity.intent(context, Destination.LIVE)
        val stop = PendingIntent.getService(context, 1, Intent(context, GlassesService::class.java).setAction(GlassesService.ACTION_STOP_LIVE), PendingIntent.FLAG_IMMUTABLE)
        val builder = Notification.Builder(context, LIVE_CHANNEL_ID)
            .setContentTitle(context.getString(R.string.live_notification_title))
            .setContentText(context.getString(now.label))
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setOngoing(true)
            .setCategory(Notification.CATEGORY_STATUS)
            .setContentIntent(PendingIntent.getActivity(context, 4, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(Notification.Action.Builder(null, context.getString(R.string.live_stop), stop).build())
        if (now.since > 0) builder.setWhen(now.since).setShowWhen(true).setUsesChronometer(true)
        if (Build.VERSION.SDK_INT >= 36) {
            builder.setShortCriticalText(now.badge)
            // setRequestPromotedOngoing exists from Android 16.1.
            if (Build.VERSION.SDK_INT_FULL >= Build.VERSION_CODES_FULL.BAKLAVA_1) builder.setRequestPromotedOngoing(true)
        }
        return builder.build()
    }

    /** The connection notification: the home's word for the pair and the batteries, which [text] spells out for TalkBack. */
    data class Status(val title: String, val glasses: Int?, val charging: Boolean, val case: Int?, val text: String?) : Shown

    fun status(state: GlassesState, glimpse: WidgetSnapshot): Status {
        val title = context.getString(if (state.diagnosis == Diagnosis.EVICTED) R.string.connection_key_refused else glimpse.mood.words())
        val text = listOfNotNull(
            glimpse.glasses?.let { context.getString(if (glimpse.charging) R.string.notify_glasses_charging else R.string.notify_glasses, it) },
            glimpse.case?.let { context.getString(R.string.widget_case, it) },
        ).joinToString(" · ").ifEmpty { null }
        return Status(title, glimpse.glasses, glimpse.charging, glimpse.case, text)
    }

    private fun notification(status: Status): Notification =
        Notification.Builder(context, CHANNEL_ID)
            .setContentTitle(status.title)
            .setContentText(status.text)
            .setShowWhen(false)
            .setStyle(Notification.DecoratedCustomViewStyle())
            .setCustomContentView(statusViews(status))
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setOngoing(true)
            .setContentIntent(
                PendingIntent.getActivity(
                    context,
                    0,
                    Intent(context, MainActivity::class.java),
                    PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .build()

    /** The widget's look in the shade: icons and numbers, tinted with the shade's own text colour. */
    private fun statusViews(status: Status): RemoteViews {
        val v = RemoteViews(context.packageName, R.layout.notification_glasses)
        v.setTextViewText(R.id.title, status.title)
        val numbers = status.glasses != null || status.case != null
        v.setViewVisibility(R.id.readouts, if (numbers) View.VISIBLE else View.GONE)
        if (numbers) {
            v.setContentDescription(R.id.readouts, status.text)
            for (icon in listOf(R.id.glasses_icon, R.id.bolt, R.id.case_icon)) {
                v.setColorStateListAttr(icon, "setImageTintList", android.R.attr.textColorSecondary)
            }
            val glasses = if (status.glasses != null) View.VISIBLE else View.GONE
            v.setViewVisibility(R.id.glasses_icon, glasses)
            v.setViewVisibility(R.id.glasses, glasses)
            status.glasses?.let { v.setTextViewText(R.id.glasses, "$it%") }
            v.setViewVisibility(R.id.bolt, if (status.charging && status.glasses != null) View.VISIBLE else View.GONE)
            val case = if (status.case != null) View.VISIBLE else View.GONE
            v.setViewVisibility(R.id.case_icon, case)
            v.setViewVisibility(R.id.case_level, case)
            status.case?.let { v.setTextViewText(R.id.case_level, "$it%") }
        }
        return v
    }

    /** The silent connection and Live channels. */
    fun createChannels() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.connection_channel_name),
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            setShowBadge(false)
            enableVibration(false)
            enableLights(false)
        }
        context.getSystemService(NotificationManager::class.java)
            .createNotificationChannel(channel)
        // A Live Update needs more than low importance; it stays silent all the same.
        val live = NotificationChannel(LIVE_CHANNEL_ID, context.getString(R.string.live_notification_title), NotificationManager.IMPORTANCE_DEFAULT).apply {
            setShowBadge(false)
            setSound(null, null)
            enableVibration(false)
            enableLights(false)
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(live)
    }

    private companion object {
        const val CHANNEL_ID = "connection"
        const val LIVE_CHANNEL_ID = "live"
    }
}
