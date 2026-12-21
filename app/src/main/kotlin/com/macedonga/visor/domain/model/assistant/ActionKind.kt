package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder

/** Which of Visor's own tools a [ToolAction] was, for the app to word. Kept in the diary as its [name]. */
@Serializable(ActionKind.Stored::class)
sealed interface ActionKind {
    data object Directions : ActionKind
    data object PlayMedia : ActionKind
    data object Call : ActionKind
    data object SendText : ActionKind
    data object ReplyMessage : ActionKind
    data object FindPhone : ActionKind
    data object SetReminder : ActionKind
    data object DeleteReminder : ActionKind
    data class Media(val control: MediaControl) : ActionKind
    data class Camera(val action: CameraAction) : ActionKind

    /** A server's tool, or an app's: worded as it gave it. */
    data object Server : ActionKind

    /** A kind this version does not know, kept as it was written. */
    data class Other(val written: String) : ActionKind

    /** The tool's name, as the diary keeps it. */
    val name: String
        get() = when (this) {
            Directions -> "directions"
            PlayMedia -> "play_media"
            Call -> "call"
            SendText -> "send_text"
            ReplyMessage -> "reply_message"
            FindPhone -> "find_phone"
            SetReminder -> "set_reminder"
            DeleteReminder -> "delete_reminder"
            is Media -> control.name.lowercase()
            is Camera -> action.tool
            Server -> ""
            is Other -> written
        }

    /** As a plain string, the way the diary has always kept it. */
    object Stored : KSerializer<ActionKind> {
        override val descriptor = PrimitiveSerialDescriptor("ActionKind", PrimitiveKind.STRING)
        override fun serialize(encoder: Encoder, value: ActionKind) = encoder.encodeString(value.name)
        override fun deserialize(decoder: Decoder) = of(decoder.decodeString())
    }

    companion object {
        // Lazy: the variants are made after this interface, and would be null here yet.
        private val named: Map<String, ActionKind> by lazy {
            (listOf(Directions, PlayMedia, Call, SendText, ReplyMessage, FindPhone, SetReminder, DeleteReminder, Server) +
                MediaControl.entries.map(::Media) + CameraAction.entries.map(::Camera)).associateBy { it.name }
        }

        fun of(name: String): ActionKind = named[name] ?: Other(name)
    }
}
