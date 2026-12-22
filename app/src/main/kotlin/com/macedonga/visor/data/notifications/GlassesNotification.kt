package com.macedonga.visor.data.notifications

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.meta.wearable.notification.NotificationData
import com.macedonga.visor.data.proto.meta.wearable.notification.chunkEnvelope
import com.macedonga.visor.data.proto.meta.wearable.notification.foAMessageNotificationExtras
import com.macedonga.visor.data.proto.meta.wearable.notification.mirroredNotificationExtras
import com.macedonga.visor.data.proto.meta.wearable.notification.nativeMessageNotificationExtras
import com.macedonga.visor.data.proto.meta.wearable.notification.notificationData
import com.macedonga.visor.data.proto.meta.wearable.notification.removeNotificationRequest
import com.macedonga.visor.data.proto.meta.wearable.notification.timestamp
import com.macedonga.visor.data.proto.meta.wearable.notification.userAction
import java.util.UUID

/** One notification as the glasses' NotificationData takes it (wearable/notification protos). */
data class GlassesNotification(
    val key: String,
    val pkg: String,
    val appName: String,
    val title: String,
    val text: String,
    val postTime: Long,
    // NotificationType: 1 incoming message, 7 apps, 14 mirrored (glasses without a display drop it).
    val type: Int,
    // NotificationProvider: one of the PROVIDER_ values.
    val provider: Int,
    val sender: String = "",
    // The provider's id for the sender (a WhatsApp jid, a phone number), which the glasses look up in their contacts.
    val senderId: String = "",
    val threadId: String = "",
    val isGroup: Boolean = false,
    val groupName: String = "",
    val actions: List<String> = emptyList(),
    val icon: ByteArray? = null,
    val importance: Int = 3,
    val flags: Int = 0,
    val category: String? = null,
    val channel: String? = null,
    // The uuid this notification carries, which a removal names.
    val uuid: String = UUID.randomUUID().toString(),
) {
    /** A single ChunkEnvelope holding the NotificationData. */
    fun envelope(): ByteArray = chunkEnvelope {
        identifier = UUID.randomUUID().toString()
        index = 0
        isFinalChunk = true
        chunk = data().toByteString()
    }.toByteArray()

    private fun data(): NotificationData {
        // Inside a builder a bare name is the message's field.
        val n = this
        return notificationData {
            if (n.key.isNotEmpty()) identifier = n.key
            typeValue = n.type
            if (n.title.isNotEmpty()) title = n.title
            if (n.text.isNotEmpty()) subtitle = n.text
            if (n.pkg.isNotEmpty()) appIdentifier = n.pkg
            timestamp = timestamp {
                seconds = n.postTime / 1000
                nanos = (n.postTime % 1000).toInt() * 1_000_000
            }
            n.actions.forEachIndexed { i, a ->
                actions += userAction {
                    actionDisplayName = a
                    actionID = i
                }
            }
            n.icon?.let { icon = it.toByteString() }
            importance = n.importance.coerceAtLeast(0)
            // As the Meta app sends them: a message is known by its uuid's hash, a mirrored one by its push id.
            if (n.uuid.isNotEmpty()) {
                if (n.type == TYPE_MIRRORED) pushId = n.uuid else hashCode = n.uuid.hashCode()
            }
            when (n.provider) {
                // The glasses announce the thread by its name and say "unknown contact" without it.
                PROVIDER_MESSENGER, PROVIDER_WHATSAPP, PROVIDER_INSTAGRAM -> foaMessage =
                    foAMessageNotificationExtras {
                        val who = n.sender.ifEmpty { n.title }
                        if (n.isGroup && n.groupName.isNotEmpty()) groupChatName = n.groupName
                        threadId = n.threadId.ifEmpty { n.key }
                        // Explicit TEXT, so the Display offers smart replies: an absent type reads as none.
                        messageTypeValue = 0
                        if (n.isGroup) isGroupThread = true
                        if (n.provider == PROVIDER_WHATSAPP) isE2EEThread = true
                        if (n.senderId.isNotEmpty()) senderID = n.senderId
                        senderName = who
                        threadName = if (n.isGroup) n.groupName.ifEmpty { n.title } else who
                        messageId = n.key
                        msgTimestamp = n.postTime
                    }
                // The Display's Messages app files it by threadId and senderId.
                PROVIDER_NATIVE, PROVIDER_SMS -> nativeMessage = nativeMessageNotificationExtras {
                    threadId = n.threadId.ifEmpty { n.key }
                    threadName =
                        if (n.isGroup) n.groupName.ifEmpty { n.title } else n.sender.ifEmpty { n.title }
                    if (n.senderId.isNotEmpty()) senderID = n.senderId
                    senderName = n.sender.ifEmpty { n.title }
                    if (n.isGroup) isGroupThread = true
                    isSharedContact = true
                }
            }
            if (n.type == TYPE_MIRRORED) mirrored = mirroredNotificationExtras {
                appName = n.appName
                flags = n.flags
                n.category?.let { category = it }
                notificationKey = n.key
                n.channel?.let { channelId = it }
            }
            notificationProviderValue = n.provider
            if (n.uuid.isNotEmpty()) uuid = n.uuid
        }
    }

    companion object {
        const val SVC = 46
        const val MT_UPSERT_CHUNK = 1
        const val MT_REMOVE = 1022
        const val TYPE_INCOMING_MESSAGE = 1
        const val TYPE_MIRRORED = 14
        const val PROVIDER_MESSENGER = 1
        const val PROVIDER_WHATSAPP = 2
        const val PROVIDER_NATIVE = 3
        const val PROVIDER_INSTAGRAM = 4
        const val PROVIDER_SMS = 7
        const val PROVIDER_MIRRORED = 8

        /**
         * svc46 type 1022: takes away the notification [key] sent with [provider]. As the Meta app sends it: by key and
         * provider, with a fresh [hashCode] of its own, the hash of a random uuid.
         */
        fun removal(key: String, provider: Int, hashCode: Int = UUID.randomUUID().hashCode()): ByteArray =
            removeNotificationRequest {
                this.identifier = key
                this.notificationProviderValue = provider
                this.hashCode = hashCode
            }.toByteArray()
    }
}
