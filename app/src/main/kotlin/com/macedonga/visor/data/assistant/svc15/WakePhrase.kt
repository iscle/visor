package com.macedonga.visor.data.assistant.svc15

/** "Hey Meta" and the wearer's own wake phrase, as the phone hears them at the start of a question. */
internal class WakePhrase(private val onPhrase: (String?) -> Unit) {
    /** The wearer's own wake phrase, enrolled on the glasses: the phone hears it and leaves it out like "Hey Meta". */
    @Volatile
    var phrase: String? = null
        set(value) {
            val phrase = value?.trim()?.ifBlank { null }
            field = phrase
            val words =
                phrase?.split(Regex("[^\\p{L}\\p{N}]+"))?.filter { it.isNotEmpty() }.orEmpty()
            val pattern = words.joinToString("[\\s,.!?-]*") { Regex.escape(it) }.ifEmpty { null }
            customStart = pattern?.let { Regex("^$it[\\s,.!?]+", RegexOption.IGNORE_CASE) }
            customOnly = pattern?.let { Regex("^$it[\\s,.!?]*$", RegexOption.IGNORE_CASE) }
            onPhrase(phrase)
        }

    @Volatile
    var customStart: Regex? = null
        private set

    @Volatile
    private var customOnly: Regex? = null

    fun isWakeWordOnly(text: String): Boolean =
        WAKE_WORD_ONLY.matches(text) || customOnly?.matches(text) == true

    /** Only "Hey Meta", in any of the ways it is heard. */
    fun isMetaOnly(text: String): Boolean = WAKE_WORD_ONLY.matches(text)

    /** [text] without the wearer's own wake phrase at its start. */
    fun withoutCustomWake(text: String): String =
        customStart?.let { text.trim().replace(it, "").trim().ifEmpty { null } } ?: text

    /** [text] without a wake phrase at its start, such as "Hey Meta," or "Хей, мета". */
    fun withoutWakeWord(text: String): String =
        withoutCustomWake(text.trim().replace(WAKE_WORD_START, "").trim())

    companion object {
        private val WAKE_WORD_ONLY = Regex(
            "^((hey|hej|hi|ehi|ei|ok|okay)?[ ,]*(meta|mata|metta|matta|meda)|(хей|хэй|хай|эй)([ ,]+(мета|мэта|метта|мэтта|это|вета))?|мета|мэта|метта|мэтта|вета|всем[ ,]+это)[.!?]*$",
            RegexOption.IGNORE_CASE,
        )

        // A wake phrase at the start of a question, with the punctuation after it.
        private val WAKE_WORD_START = Regex(
            "^((hey|hej|hi|ehi|ei|ok|okay)?[ ,]*(meta|mata|metta|matta|meda)|(хей|хэй|хай|эй)([ ,]+(мета|мэта|метта|мэтта|это|вета))?|мета|мэта|метта|мэтта|вета|всем[ ,]+это)[ ,.!?]+",
            RegexOption.IGNORE_CASE,
        )
    }
}
