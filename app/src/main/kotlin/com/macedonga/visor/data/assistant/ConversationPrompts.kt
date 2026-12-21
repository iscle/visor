package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.mcp.PHOTO_BASE64
import com.macedonga.visor.data.assistant.mcp.PHOTO_DATA_URL
import com.macedonga.visor.data.assistant.mcp.Toolbox
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/** The system prompts: who the model is, for whom it answers, what it remembers and which tools it has. */
internal class ConversationPrompts(
    private val memory: WearerMemory,
    private val phoneTools: PhoneTools,
    private val handsetTools: HandsetTools,
) {
    /** A text answer's prompt, before [audio] and [tail]; [withPhoto]: a photo came or can be taken. */
    fun answer(audience: Audience, locale: Locale, canEnd: Boolean, box: Toolbox, withPhoto: Boolean): String =
        (if (audience == Audience.PHONE) PHONE_PROMPT else SYSTEM_PROMPT) +
                " It is ${now()}." +
                (if (audience == Audience.GLASSES) " The glasses are set to ${
                    locale.getDisplayLanguage(
                        Locale.ENGLISH
                    )
                }." else "") +
                memory.prompt() +
                phoneTools.prompt + handsetTools.prompt +
                (if (canEnd) END_PROMPT else "") +
                box.prompt +
                (if (withPhoto && box.tools.isNotEmpty()) PHOTO_PROMPT else "")

    /** A live session's whole prompt; [withPhoto]: the session sees, or a photo can be taken. */
    fun live(locale: Locale, box: Toolbox, withPhoto: Boolean, note: String, instructions: String): String =
        SYSTEM_PROMPT +
                " It is ${now()}." +
                " The glasses are set to ${locale.getDisplayLanguage(Locale.ENGLISH)}." +
                memory.prompt() +
                phoneTools.prompt + handsetTools.prompt +
                box.prompt +
                (if (withPhoto && box.tools.isNotEmpty()) PHOTO_PROMPT else "") +
                tail(note, instructions)

    /** For a question sent as audio, with the wearer's own [wakePhrase] when one is enrolled. */
    fun audio(wakePhrase: String?): String =
        wakePhrase?.let { AUDIO_PROMPT.replace("\"Hey Meta\"", "\"Hey Meta\" or \"$it\"") }
            ?: AUDIO_PROMPT

    /** The turn's own note, then the wearer's instructions. */
    fun tail(note: String, instructions: String): String =
        (if (note.isNotBlank()) " $note" else "") +
                if (instructions.isNotBlank()) " $instructions" else ""

    private fun now() = ZonedDateTime.now().format(
        DateTimeFormatter.ofPattern(
            "EEEE d MMMM yyyy, HH:mm",
            Locale.ENGLISH
        )
    )

    private companion object {
        const val SYSTEM_PROMPT =
            "You are the voice assistant in a pair of Meta smart glasses, run by the wearer's own app, Visor. " +
                    "Everything you write is spoken aloud through the glasses' speakers, so answer in one to three short, " +
                    "natural sentences unless asked for more. No lists, markdown, emoji, URLs or citations. " +
                    "Reply in the language the wearer speaks. When an image is attached, it is what the wearer is looking at " +
                    "through the glasses' camera right now."
        const val PHONE_PROMPT =
            "You are the assistant of a person who wears Meta smart glasses, run by their own app, Visor. Right now " +
                    "they are writing to you in the app on their phone, often to continue what they asked the glasses; your " +
                    "answer is shown there as text, not spoken. Be direct and brief: a few short paragraphs at most, plain " +
                    "text without markdown or emoji. Reply in the language they write in."
        const val AUDIO_PROMPT =
            " The wearer's spoken question is attached as audio from the glasses' microphone. It may " +
                    "begin with the wake phrase \"Hey Meta\"; ignore the wake phrase and answer what follows, in the language the wearer spoke."
        const val END_PROMPT =
            " After each answer the glasses keep listening. When the wearer thanks you, says goodbye, " +
                    "says they need nothing more or turns down what you offered, call end_conversation and answer in a few words."

        // A tool takes the glasses' photo by a placeholder; DefaultMcpRepository puts the photo in its place.
        const val PHOTO_PROMPT =
            " When a glasses photo is available, hand it to a tool by writing \"$PHOTO_BASE64\" as " +
                    "that argument's value for the JPEG as base64, or \"$PHOTO_DATA_URL\" for it as a data URL; Visor puts the photo there."
    }
}
