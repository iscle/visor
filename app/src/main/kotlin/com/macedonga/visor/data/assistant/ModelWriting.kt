package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.NoteSummary
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.TextsField
import com.macedonga.visor.domain.util.VisorJson
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** What the model writes outside the conversation, through [providers]: a sentence to say, the diary's lines, a note's summary. */
internal class ModelWriting(private val providers: ProviderRouter) {
    /** One sentence for the wearer, in [locale]'s language, written from [what]. */
    suspend fun phrase(c: AssistantConfig, what: String, locale: Locale): String {
        val system = "You write one short sentence that smart glasses speak to their wearer, in " +
                "${locale.getDisplayLanguage(Locale.ENGLISH)}. Answer with that sentence only."
        return providers.write(c, c.model, system, what, 200)
    }

    /** A day's lines for the diary, in [locale]'s language, from [exchanges] in order; with the lines' own model if one is set. */
    suspend fun dayLines(c: AssistantConfig, exchanges: String, locale: Locale): String {
        val system =
            "You keep the diary of a person who wears smart glasses with a voice assistant. From the day's " +
                    "exchanges with the assistant, write the day's entry: one to three short sentences in " +
                    "${locale.getDisplayLanguage(Locale.ENGLISH)}, in the second person (\"You asked about...\"), dry and precise, " +
                    "naming the actual subjects, places and things looked at, in the order they came. No times, no greeting, no " +
                    "judgement, no markdown. Answer with the entry only."
        return providers.write(c, c.linesModel.ifBlank { c.model }, system, exchanges, 300)
    }

    /** A voice note's title, summary and action items, in [locale]'s language, from its [transcript]. */
    suspend fun noteSummary(c: AssistantConfig, transcript: String, locale: Locale): NoteSummary {
        val system =
            "You sum up a voice note that a person recorded with their smart glasses, from the phone's " +
                    "transcript of it, which may have recognition mistakes. Answer in ${
                        locale.getDisplayLanguage(
                            Locale.ENGLISH
                        )
                    } " +
                    "with a JSON object only, no markdown: {\"title\": a title of a few words, \"summary\": the note's content " +
                    "in a few short sentences, \"action_items\": an array of the things to do it names, empty when none}."
        return providers.write(c, c.model, system, transcript, NOTE_TOKENS).toNoteSummary()
    }

    private companion object {
        // A long note's summary and its list, with room to spare.
        const val NOTE_TOKENS = 1500
    }
}

/** What a model wrote for a note: JSON, perhaps inside a code fence or after a word of its own. */
internal fun String.toNoteSummary(): NoteSummary {
    val from = this.indexOf('{')
    val to = this@toNoteSummary.lastIndexOf('}')
    val read = (if (from >= 0 && to > from) this.substring(from, to + 1) else null)
        ?.let { runCatching { VisorJson.decodeFromString<WrittenNote>(it) }.getOrNull() }
        ?: return NoteSummary("", this.trim(), emptyList())
    return NoteSummary(
        read.title.trim(),
        read.summary.trim(),
        read.actions.orEmpty().map { it.trim() }.filter { it.isNotEmpty() })
}

@Serializable
private class WrittenNote(
    @Serializable(LooseString::class) val title: String = "",
    @Serializable(LooseString::class) val summary: String = "",
    @SerialName("action_items") val actions: TextsField = null,
)
