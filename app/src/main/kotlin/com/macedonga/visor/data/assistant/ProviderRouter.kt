package com.macedonga.visor.data.assistant

import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.DEFAULT_CLAUDE_MODEL
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.WebSearch

/** Which of the providers' APIs a request goes to: the one that can search and hear when it is asked to. */
internal class ProviderRouter(
    private val claude: ClaudeClient,
    private val chat: ChatCompletionsClient,
    private val responses: ResponsesClient,
    private val gemini: GeminiClient,
) {
    /** One answer from the provider, through the API that can [search] and take [audio] when asked to. */
    suspend fun ask(
        c: AssistantConfig,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        audio: ByteArray?,
        tokens: Int,
        search: Boolean,
        turn: Turn,
    ): String {
        val model = c.answerModel
        return when {
            c.provider == Provider.CLAUDE -> claude.ask(
                c,
                model,
                system,
                past,
                question,
                image,
                tokens,
                search,
                turn
            )

            c.provider == Provider.CHATGPT -> responses.ask(
                c,
                model,
                system,
                past,
                question,
                image,
                audio,
                tokens,
                search,
                turn
            )

            (search || audio != null) && c.provider.search == WebSearch.GEMINI -> gemini.ask(
                c,
                model,
                system,
                past,
                question,
                image,
                audio,
                tokens,
                search,
                turn
            )

            search && c.provider.search == WebSearch.RESPONSES -> responses.ask(
                c,
                model,
                system,
                past,
                question,
                image,
                audio,
                tokens,
                true,
                turn
            )

            else -> chat.ask(
                c,
                model,
                system,
                past,
                question,
                image,
                audio,
                tokens,
                turn,
                if (search) chatSearch(c.provider) else null
            )
        }
    }

    /** One text written from [text] by [model], outside the conversation and without tools. */
    suspend fun write(
        c: AssistantConfig,
        model: String,
        system: String,
        text: String,
        tokens: Int
    ): String = when (c.provider) {
        Provider.CLAUDE -> claude.ask(
            c,
            model.ifBlank { DEFAULT_CLAUDE_MODEL },
            system,
            emptyList(),
            text,
            null,
            tokens,
            false,
            null
        )

        Provider.CHATGPT -> responses.ask(
            c,
            model.ifBlank { c.answerModel },
            system,
            emptyList(),
            text,
            null,
            null,
            tokens,
            false,
            null
        )

        else -> chat.ask(c, model, system, emptyList(), text, null, null, tokens, null)
    }.trim().also { check(it.isNotEmpty()) { "the model gave an empty answer" } }

    companion object {
        /** The search tool a server runs inside a Chat Completions request. */
        fun chatSearch(provider: Provider): String? = when (provider.search) {
            WebSearch.OPENROUTER -> "openrouter:web_search"
            WebSearch.GROQ -> "browser_search"
            else -> null
        }
    }
}
