package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.decodeFromJsonElement

/** What the model remembers of the wearer, kept in [diary]: how it is told, and its remember and forget tools. */
internal class WearerMemory(private val diary: DefaultDiaryRepository) {
    val tools: List<ToolSpec> = listOf(
        ToolSpec("remember", REMEMBER_HELP, schema("fact", FACT_HELP)),
        ToolSpec("forget", FORGET_HELP, schema("id", "The fact's id.")),
    )

    /** What the model knows of the wearer, and how to keep it. */
    fun prompt(): String {
        val known = diary.memories.value
        return " You can keep lasting facts about the wearer with the remember tool, and drop wrong or outdated ones with " +
                "forget. When the wearer mentions something that would help in later conversations (people and their names, " +
                "where they live or work, preferences, plans, what they own), end your answer by asking whether to remember " +
                "it, as in \"Should I remember that you work at the hospital?\". Call remember only once they say yes, or " +
                "when they ask you to remember something, and then say in a few words that it is in your memories. Forget " +
                "when they ask you to, saying so. Never keep the moment's small talk, and always give your answer too." +
                if (known.isEmpty()) " You remember nothing about the wearer yet." else
                    " What you remember about the wearer, with each fact's id: " + known.joinToString(
                        " "
                    ) { "[${it.id}] ${it.text}" }
    }

    /** Remember or forget, with what was kept added to [remembered]; null for any other tool. */
    fun run(name: String, input: JsonObject, remembered: MutableList<String>): ToolResult? {
        if (name == "remember") {
            val fact = VisorJson.decodeFromJsonElement<Fact>(input).fact.trim()
            if (fact.isEmpty()) return ToolResult("nothing to remember", true)
            diary.remember(fact)
            remembered += fact
            return ToolResult("kept", false)
        }
        if (name == "forget") {
            return if (diary.forget(VisorJson.decodeFromJsonElement<Fact>(input).id) != null) ToolResult(
                "forgotten",
                false
            ) else ToolResult("no such fact", true)
        }
        return null
    }

    /** What the model writes to remember a fact, or to forget one. */
    @Serializable
    private class Fact(
        @Serializable(LooseString::class) val fact: String = "",
        @Serializable(LooseString::class) val id: String = ""
    )

    private companion object {
        const val REMEMBER_HELP = "Keep a lasting fact about the wearer for later conversations."
        const val FORGET_HELP =
            "Drop a fact you remember that is wrong or outdated, or that the wearer asks you to forget."
        const val FACT_HELP =
            "One short sentence addressed to the wearer, in their language, e.g. \"Your sister is called Giulia.\""

        fun schema(field: String, help: String) =
            InputSchema.of(field to InputSchema.text(help), required = listOf(field))
    }
}
