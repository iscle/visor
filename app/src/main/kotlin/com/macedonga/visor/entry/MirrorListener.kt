package com.macedonga.visor.entry

import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.macedonga.visor.data.notifications.NotificationMirror
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject

/** Android's notification listener: what it posts and removes goes to [NotificationMirror]. */
@AndroidEntryPoint
class MirrorListener : NotificationListenerService() {
    @Inject
    lateinit var mirror: NotificationMirror

    override fun onListenerConnected() = mirror.connected { activeNotifications.orEmpty().toList() }

    override fun onListenerDisconnected() = mirror.disconnected()

    override fun onNotificationPosted(sbn: StatusBarNotification, rankingMap: RankingMap) = mirror.posted(sbn, rankingMap)

    override fun onNotificationRemoved(sbn: StatusBarNotification) = mirror.removed(sbn)
}
