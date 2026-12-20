package com.macedonga.visor.data.notifications

import com.macedonga.visor.domain.util.Wire
import java.io.ByteArrayOutputStream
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
    /** svc46 type 1: a single ChunkEnvelope holding the NotificationData. */
    fun envelope(): ByteArray = Wire.message {
        string(1, UUID.randomUUID().toString())
        varint(2, 0)
        varint(3, 1)
        bytes(4, data())
    }

    private fun data(): ByteArray = Wire.message {
        text(1, key)
        varint(2, type.toLong())
        text(3, title)
        text(4, text)
        text(5, pkg)
        message(7) {
            varint(1, postTime / 1000)
            varint(2, (postTime % 1000) * 1_000_000)
        }
        actions.forEachIndexed { i, a ->
            message(8) {
                string(1, a)
                varint(2, i.toLong())
            }
        }
        icon?.let { bytes(9, it) }
        varint(10, importance.toLong().coerceAtLeast(0))
        text(11, uuid)
        when (provider) {
            // Messenger, WhatsApp, Instagram: FoAMessageNotificationExtras. The glasses
            // announce the thread by threadName (14) and say "unknown contact" without it.
            PROVIDER_MESSENGER, PROVIDER_WHATSAPP, PROVIDER_INSTAGRAM -> message(12) {
                val who = sender.ifEmpty { title }
                if (isGroup && groupName.isNotEmpty()) string(1, groupName)
                string(2, threadId.ifEmpty { key })
                // Explicit TEXT, so the Display offers smart replies: an absent type reads as none.
                varint(9, 0)
                if (isGroup) varint(10, 1)
                if (provider == PROVIDER_WHATSAPP) varint(11, 1)
                if (senderId.isNotEmpty()) string(12, senderId)
                string(13, who)
                string(14, if (isGroup) groupName.ifEmpty { title } else who)
                string(15, key)
                varint(17, postTime)
            }
            // Native and SMS: NativeMessageNotificationExtras {1 phone number, 7 threadId, 8 threadName, 11 senderID,
            // 12 senderName, 16 shared contact}. The Display's Messages app files it by threadId and senderID.
            PROVIDER_NATIVE, PROVIDER_SMS -> message(13) {
                if (senderId.isNotEmpty()) string(1, senderId)
                string(7, threadId.ifEmpty { key })
                string(8, if (isGroup) groupName.ifEmpty { title } else sender.ifEmpty { title })
                if (senderId.isNotEmpty()) string(11, senderId)
                string(12, sender.ifEmpty { title })
                varint(16, 1)
            }
        }
        if (type == TYPE_MIRRORED) message(14) {
            string(1, appName)
            varint(2, flags.toLong() and 0xffffffffL)
            category?.let { string(3, it) }
            string(4, key)
            channel?.let { string(6, it) }
        }
        varint(16, provider.toLong())
        text(20, uuid)
        varint(22, 0)
    }

    // An empty text is left out.
    private fun Wire.Writer.text(field: Int, value: String) {
        if (value.isNotEmpty()) string(field, value)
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

        /** svc46 type 1022: takes away the notification [key] sent with [provider] and [uuid]. */
        fun removal(key: String, provider: Int, uuid: String): ByteArray =
            Wire.message { string(1, key); varint(2, provider.toLong()); string(6, uuid) }
    }
}
