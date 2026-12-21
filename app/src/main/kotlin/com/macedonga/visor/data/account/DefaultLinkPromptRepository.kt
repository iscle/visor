package com.macedonga.visor.data.account

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.macedonga.visor.R
import com.macedonga.visor.data.components.AppComponents
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.communicate.TriggerProviderLinking
import com.macedonga.visor.data.proto.meta.communicate.triggerProviderLinkingResponse
import com.macedonga.visor.domain.model.account.LinkedAccountType
import com.macedonga.visor.domain.model.setup.Destination
import com.macedonga.visor.domain.repository.account.LinkPromptRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * svc70 type 28, TriggerProviderLinking: a Display app's "Open on phone". As the Meta app does, the phone posts a
 * notification that opens its linking page, here Accounts with the asked account first, and answers whether it did.
 */
@Singleton
class DefaultLinkPromptRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val components: AppComponents,
    private val log: DefaultEventLogRepository,
) : LinkPromptRepository {
    /** The account the glasses last asked for, for the Accounts page to put first; Messenger rides on Facebook. */
    private val _asked = MutableStateFlow<LinkedAccountType?>(null)
    override val asked: StateFlow<LinkedAccountType?> = _asked.asStateFlow()

    override fun answered() {
        _asked.value = null
    }

    suspend fun trigger(request: TriggerProviderLinking, reply: Int, connection: DataXConnection) {
        val provider = request.provider
        val name = PROVIDERS[provider]
        val account = ACCOUNTS[provider]
        val reconnect = request.scenario == SCENARIO_RECONNECT
        val shown = name != null && account != null && show(name, reconnect)
        if (shown) _asked.value = account
        log.add("Accounts: the glasses asked to link ${name ?: "provider $provider"} on the phone" + if (shown) "" else "; not shown")
        val answer = triggerProviderLinkingResponse {
            requestId = request.requestId
            success = shown
        }
        connection.send(reply, answer.toByteArray(), messageType = MT_RESPONSE)
    }

    private fun show(name: String, reconnect: Boolean): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        if (!manager.areNotificationsEnabled()) return false
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, context.getString(R.string.link_channel), NotificationManager.IMPORTANCE_DEFAULT),
        )
        if (manager.getNotificationChannel(CHANNEL)?.importance == NotificationManager.IMPORTANCE_NONE) return false
        val open = PendingIntent.getActivity(
            context, 3,
            components.screen(Destination.ACCOUNTS).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notification = Notification.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_visor)
            .setContentTitle(context.getString(if (reconnect) R.string.link_reconnect_title else R.string.link_title, name))
            .setContentIntent(open)
            .setAutoCancel(true)
            .build()
        manager.notify(NOTIFICATION_ID, notification)
        return true
    }

    companion object {
        const val MT_TRIGGER = 28
        private const val MT_RESPONSE = 29
        private const val SCENARIO_RECONNECT = 1
        private const val CHANNEL = "linking"
        private const val NOTIFICATION_ID = 9

        // CommunicateProvider, as the Meta app numbers it.
        private val PROVIDERS = mapOf(1 to "Messenger", 2 to "WhatsApp", 4 to "Instagram", 6 to "Facebook", 7 to "Threads")

        // The svc89 account each is linked as; WhatsApp has none (see DefaultAccountLinkRepository).
        private val ACCOUNTS = mapOf(
            1 to LinkedAccountType.FACEBOOK, 4 to LinkedAccountType.INSTAGRAM,
            6 to LinkedAccountType.FACEBOOK, 7 to LinkedAccountType.THREADS,
        )
    }
}
