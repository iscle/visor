package com.macedonga.visor.data.assistant

import android.util.Base64
import com.macedonga.visor.data.assistant.api.ChatAnswer
import com.macedonga.visor.data.assistant.api.ChatImage
import com.macedonga.visor.data.assistant.api.ChatRequest
import com.macedonga.visor.data.assistant.api.ChatSaid
import com.macedonga.visor.data.assistant.api.ChatTool
import com.macedonga.visor.data.assistant.api.ChatToolResult
import com.macedonga.visor.data.assistant.api.ClaudeAnswer
import com.macedonga.visor.data.assistant.api.ClaudeBlock
import com.macedonga.visor.data.assistant.api.ClaudeImage
import com.macedonga.visor.data.assistant.api.ClaudeRequest
import com.macedonga.visor.data.assistant.api.ClaudeSearch
import com.macedonga.visor.data.assistant.api.ClaudeTool
import com.macedonga.visor.data.assistant.api.ClaudeToolResult
import com.macedonga.visor.data.assistant.api.Empty
import com.macedonga.visor.data.assistant.api.FunctionOutput
import com.macedonga.visor.data.assistant.api.FunctionTool
import com.macedonga.visor.data.assistant.api.GeminiAnswer
import com.macedonga.visor.data.assistant.api.GeminiData
import com.macedonga.visor.data.assistant.api.GeminiFunction
import com.macedonga.visor.data.assistant.api.GeminiPart
import com.macedonga.visor.data.assistant.api.GeminiRequest
import com.macedonga.visor.data.assistant.api.GeminiResult
import com.macedonga.visor.data.assistant.api.GeminiSaid
import com.macedonga.visor.data.assistant.api.GeminiThinking
import com.macedonga.visor.data.assistant.api.GeminiTool
import com.macedonga.visor.data.assistant.api.GeminiTurn
import com.macedonga.visor.data.assistant.api.InputAudio
import com.macedonga.visor.data.assistant.api.InputImage
import com.macedonga.visor.data.assistant.api.InputText
import com.macedonga.visor.data.assistant.api.PartsMessage
import com.macedonga.visor.data.assistant.api.ResponseItem
import com.macedonga.visor.data.assistant.api.ResponsesAnswer
import com.macedonga.visor.data.assistant.api.ResponsesRequest
import com.macedonga.visor.data.assistant.api.TextMessage
import com.macedonga.visor.data.assistant.api.TextPart
import com.macedonga.visor.data.assistant.api.ToolNamespace
import com.macedonga.visor.data.assistant.api.Typed
import com.macedonga.visor.data.assistant.api.argumentsOf
import com.macedonga.visor.data.assistant.api.element
import com.macedonga.visor.data.assistant.api.errorMessage
import com.macedonga.visor.data.assistant.mcp.ExposedTool
import com.macedonga.visor.data.assistant.mcp.McpHub
import com.macedonga.visor.data.assistant.mcp.PHOTO_BASE64
import com.macedonga.visor.data.assistant.mcp.PHOTO_DATA_URL
import com.macedonga.visor.data.assistant.mcp.Toolbox
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.text
import com.macedonga.visor.data.http.within
import com.macedonga.visor.domain.model.assistant.ANTHROPIC_API
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.DEFAULT_CLAUDE_MODEL
import com.macedonga.visor.domain.model.assistant.ModelRefused
import com.macedonga.visor.domain.model.assistant.NoteSummary
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.model.assistant.WebSearch
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.TextsField
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.wholeNumbers
import java.text.Normalizer
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.OkHttpClient

/** One question, its answer and what the tools did for it: the conversation behind the next question. */
data class Exchange(
    val question: String,
    val answer: String,
    val actions: List<ToolAction> = emptyList()
) {
    /** The question as the model reads it later: a turn sent as audio has no transcript. */
    fun asked(): String = question.ifBlank { "(spoken question)" }

    /** The answer as the model reads it later: with Visor's note of what the tools did, so words alone never pass for an action. */
    fun told(): String = if (actions.isEmpty()) answer else
        answer + " [Visor: " + actions.joinToString("; ") { "${it.server.ifEmpty { "Phone" }} · ${it.what}, " + if (it.ok) "done" else "failed" } + "]"
}

/** The conversation so far: each question and its answer. */
private fun messagesOf(past: List<Exchange>): MutableList<JsonElement> =
    past.flatMapTo(ArrayList()) {
        listOf(
            element(TextMessage("user", it.asked())),
            element(TextMessage("assistant", it.told()))
        )
    }

/**
 * An answer, what the model chose to remember while giving it, and what it did with the person's tools. [ends]: the
 * model ended the conversation, so the glasses should stop listening after the answer. [heardAudio]: the model answered
 * from the recorded question rather than a transcript.
 */
data class Reply(
    val text: String,
    val remembered: List<String> = emptyList(),
    val actions: List<ToolAction> = emptyList(),
    val ends: Boolean = false,
    val heardAudio: Boolean = false,
)

internal class LiveToolOutcome(
    val result: ToolResult,
    val photo: ByteArray?,
    val remembered: List<String>,
    val actions: List<ToolAction>,
)

internal class LiveToolset(
    val instructions: String,
    val functions: List<FunctionTool>,
    val geminiFunctions: List<GeminiFunction>,
    val call: suspend (name: String, input: JsonObject, latestFrame: ByteArray?) -> LiveToolOutcome,
)

/**
 * What one answer may use and what it did with it; [photo] is the glasses' JPEG that came with the question, [canEnd]
 * whether the model may end the conversation.
 */
private class Turn(
    val box: Toolbox,
    var photo: ByteArray? = null,
    val glasses: GlassesToolbox? = null,
    val canEnd: Boolean = false,
    val capturePhoto: (suspend () -> ByteArray?)? = null,
    val cameraAction: (suspend (CameraAction) -> Boolean)? = null,
    val apps: List<AppTool> = emptyList(),
) {
    val remembered = ArrayList<String>()
    val actions = ArrayList<ToolAction>()

    // Apps' tools by the name the model sees, which [Brain.specs] gives them.
    val appNames = HashMap<String, AppTool>()
    var ends = false
    var cameraRequested = false

    // A tool ran: asking again would run it twice.
    var toolsRan = false
}

/**
 * What an OpenAI-compatible server and model take: reasoning_effort none, max_completion_tokens for max_tokens. [thinks]:
 * the model thinks anyway, and its answer needs room for that.
 */
@Serializable
data class Fields(
    @SerialName("reasoning_off") val reasoningOff: Boolean,
    @SerialName("completion_tokens") val completionTokens: Boolean,
    val thinks: Boolean = false,
)

/** What the model writes to remember a fact, or to forget one. */
@Serializable
private class Fact(
    @Serializable(LooseString::class) val fact: String = "",
    @Serializable(LooseString::class) val id: String = ""
)

/** Who the answer is for: spoken by the glasses, or read on the phone. */
enum class Audience { GLASSES, PHONE }

/** What a model wrote for a note: JSON, perhaps inside a code fence or after a word of its own. */
internal fun noteSummaryOf(answer: String): NoteSummary {
    val from = answer.indexOf('{')
    val to = answer.lastIndexOf('}')
    val read = (if (from >= 0 && to > from) answer.substring(from, to + 1) else null)
        ?.let { runCatching { VisorJson.decodeFromString<WrittenNote>(it) }.getOrNull() }
        ?: return NoteSummary("", answer.trim(), emptyList())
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

/** Why a photo was refused before the glasses were asked: the wearer has not turned on Voice photos. */
const val VOICE_PHOTOS_OFF = "turn on Voice photos in Meta AI settings before taking photos"

/** The model behind the assistant. The conversation comes with each question, from the diary; tools from [hub], [phone] and [handset]. */
class Brain(
    private val store: AssistantConfigStore,
    private val diary: Diary,
    private val hub: McpHub,
    phone: Phone,
    private val appTools: AppTools,
    private val chatGpt: ChatGptPlan,
    handset: Handset,
    private val http: OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private val phoneTools = PhoneTools(phone)
    private val handsetTools = HandsetTools(handset) { messaging }

    /** The phone's notifications, for the message tools; the assistant sets it. */
    @Volatile
    var messaging: Messaging? = null

    private fun config() = store.config.value

    /** The wearer's own wake phrase, when one is enrolled on the glasses. */
    @Volatile
    var wakePhrase: String? = null

    private fun audioPrompt(): String =
        wakePhrase?.let { AUDIO_PROMPT.replace("\"Hey Meta\"", "\"Hey Meta\" or \"$it\"") }
            ?: AUDIO_PROMPT

    /**
     * The answer to [question] (or [audio], a WAV recording of it) after [past], with [image] (a JPEG) when the glasses
     * sent one; [canEnd] offers the end_conversation tool. Should a model refuse [audio], [fallbackQuestion] answers
     * instead and the model is marked as unable to take audio. Throws on any failure.
     */
    suspend fun answer(
        question: String,
        locale: Locale,
        past: List<Exchange> = emptyList(),
        image: ByteArray? = null,
        note: String = "",
        audience: Audience = Audience.GLASSES,
        glasses: GlassesToolbox? = null,
        canEnd: Boolean = false,
        capturePhoto: (suspend () -> ByteArray?)? = null,
        cameraAction: (suspend (CameraAction) -> Boolean)? = null,
        audio: ByteArray? = null,
        fallbackQuestion: String = "",
        byPhrase: Boolean = false,
    ): Reply = withContext(ioDispatcher) {
        // With the camera off only a stop goes without the model; the model answers the rest, its camera tools withheld.
        val keyword = if (audio == null && cameraAction != null && audience == Audience.GLASSES) {
            cameraKeyword(question, locale)?.takeIf { it in cameraTools(config()) }
        } else null
        if (keyword != null) {
            val turn = Turn(Toolbox(emptyList(), ""), cameraAction = cameraAction)
            val result = runTool(keyword.tool, JsonObject(emptyMap()), turn)
            val text = when {
                !result.isError -> ""
                result.text == VOICE_PHOTOS_OFF && locale.language == "vi" -> "Hãy bật Voice photos trong cài đặt Meta AI để chụp ảnh."
                result.text == VOICE_PHOTOS_OFF -> "Turn on Voice photos in Meta AI settings to take photos."
                locale.language == "vi" -> "Kính chưa xác nhận lệnh camera."
                else -> "The glasses did not confirm the camera command."
            }
            return@withContext Reply(text, actions = turn.actions)
        }
        val c = (if (byPhrase) config().phraseConfig else null) ?: ready()
        // The tools never stand in the way of an answer: without them the model still answers.
        val box = try {
            hub.toolbox()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toolbox(emptyList(), "")
        }
        val turn = Turn(
            box,
            image,
            glasses?.described(),
            canEnd,
            capturePhoto,
            cameraAction,
            appTools.tools()
        )
        val baseSystem = (if (audience == Audience.PHONE) PHONE_PROMPT else SYSTEM_PROMPT) +
                " It is ${
                    ZonedDateTime.now().format(
                        DateTimeFormatter.ofPattern(
                            "EEEE d MMMM yyyy, HH:mm",
                            Locale.ENGLISH
                        )
                    )
                }." +
                (if (audience == Audience.GLASSES) " The glasses are set to ${
                    locale.getDisplayLanguage(
                        Locale.ENGLISH
                    )
                }." else "") +
                memoryPrompt() +
                phoneTools.prompt + handsetTools.prompt +
                (if (canEnd) END_PROMPT else "") +
                turn.box.prompt +
                (if ((image != null || capturePhoto != null) && turn.box.tools.isNotEmpty()) PHOTO_PROMPT else "")

        fun systemFor(withAudio: Boolean) = baseSystem +
                (if (withAudio) audioPrompt() else "") +
                (if (note.isNotBlank()) " $note" else "") +
                if (c.instructions.isNotBlank()) " " + c.instructions else ""

        val recent = past.takeLast(MAX_EXCHANGES)
        val tokens = if (audience == Audience.PHONE) PHONE_TOKENS else GLASSES_TOKENS
        val search = c.webSearch && c.provider.search != null && !store.cannotSearch(c)
        val sentAudio = audio?.takeIf {
            (c.audioInput || (question.isBlank() && fallbackQuestion.isBlank())) && c.provider.audio && !store.cannotHear(
                c
            )
        }
        var usedAudio = sentAudio != null
        val prompt =
            if (usedAudio) question.ifBlank { AUDIO_TURN_TEXT } else question.ifBlank { fallbackQuestion }
        check(usedAudio || prompt.isNotBlank()) { "no question was heard" }
        suspend fun tryAsk(sys: String, q: String, wav: ByteArray?, withSearch: Boolean): String =
            try {
                ask(c, sys, recent, q, image, wav, tokens, withSearch, turn)
            } catch (error: IllegalStateException) {
                // A model that refuses the search still answers without it, and the settings say so. Not after a tool ran:
                // asking again would run it twice.
                if (!withSearch || turn.toolsRan || (error as? ModelRefused)?.why != null || !SEARCH_REFUSED.containsMatchIn(
                        error.message.orEmpty()
                    )
                ) throw error
                ask(
                    c,
                    sys,
                    recent,
                    q,
                    image,
                    wav,
                    tokens,
                    false,
                    turn
                ).also { store.markCannotSearch(c) }
            }

        val said = try {
            tryAsk(systemFor(usedAudio), prompt, sentAudio, search)
        } catch (error: IllegalStateException) {
            if (!usedAudio || turn.toolsRan || (error as? ModelRefused)?.why != null || !SEARCH_REFUSED.containsMatchIn(
                    error.message.orEmpty()
                )
            ) throw error
            store.markCannotHear(c)
            usedAudio = false
            val fallback = question.ifBlank { fallbackQuestion }.trim()
            if (fallback.isEmpty()) throw error
            tryAsk(systemFor(false), fallback, null, search && !store.cannotSearch(c))
        }
        val searched = search && !store.cannotSearch(c)
        val text = (if (searched) spoken(said) else said).replace(VISOR_NOTE, "").trim()
        check(text.isNotEmpty()) { "the model gave an empty answer" }
        Reply(text, turn.remembered, turn.actions, turn.ends, heardAudio = usedAudio)
    }

    /** One sentence for the wearer, in [locale]'s language, written from [what]; outside the conversation. */
    suspend fun phrase(what: String, locale: Locale): String = withContext(ioDispatcher) {
        val c = ready()
        val system = "You write one short sentence that smart glasses speak to their wearer, in " +
                "${locale.getDisplayLanguage(Locale.ENGLISH)}. Answer with that sentence only."
        write(c, c.model, system, what, 200)
    }

    /** A day's lines for the diary, in [locale]'s language, from [exchanges] in order; with the lines' own model if one is set. */
    suspend fun dayLines(exchanges: String, locale: Locale): String = withContext(ioDispatcher) {
        val c = ready()
        val system =
            "You keep the diary of a person who wears smart glasses with a voice assistant. From the day's " +
                    "exchanges with the assistant, write the day's entry: one to three short sentences in " +
                    "${locale.getDisplayLanguage(Locale.ENGLISH)}, in the second person (\"You asked about...\"), dry and precise, " +
                    "naming the actual subjects, places and things looked at, in the order they came. No times, no greeting, no " +
                    "judgement, no markdown. Answer with the entry only."
        write(c, c.linesModel.ifBlank { c.model }, system, exchanges, 300)
    }

    /** A voice note's title, summary and action items, in [locale]'s language, from its [transcript]. */
    suspend fun noteSummary(transcript: String, locale: Locale): NoteSummary =
        withContext(ioDispatcher) {
            val c = ready()
            val system =
                "You sum up a voice note that a person recorded with their smart glasses, from the phone's " +
                        "transcript of it, which may have recognition mistakes. Answer in ${
                            locale.getDisplayLanguage(
                                Locale.ENGLISH
                            )
                        } " +
                        "with a JSON object only, no markdown: {\"title\": a title of a few words, \"summary\": the note's content " +
                        "in a few short sentences, \"action_items\": an array of the things to do it names, empty when none}."
            noteSummaryOf(write(c, c.model, system, transcript, NOTE_TOKENS))
        }

    /** The instructions, tool declarations and runner a live audio-to-audio session shares with text answers. */
    internal suspend fun liveTools(
        locale: Locale,
        note: String,
        glasses: GlassesToolbox? = null,
        hasCamera: Boolean = false,
        capturePhoto: (suspend () -> ByteArray?)? = null,
        cameraAction: (suspend (CameraAction) -> Boolean)? = null,
    ): LiveToolset = withContext(ioDispatcher) {
        val c = config()
        val box = try {
            hub.toolbox()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            Toolbox(emptyList(), "")
        }
        val apps = appTools.tools()
        val described = glasses?.described()
        val seed = Turn(
            box,
            glasses = described,
            capturePhoto = capturePhoto,
            cameraAction = cameraAction,
            apps = apps
        )
        val allSpecs = specs(c, seed)
        val system = SYSTEM_PROMPT +
                " It is ${
                    ZonedDateTime.now().format(
                        DateTimeFormatter.ofPattern(
                            "EEEE d MMMM yyyy, HH:mm",
                            Locale.ENGLISH
                        )
                    )
                }." +
                " The glasses are set to ${locale.getDisplayLanguage(Locale.ENGLISH)}." +
                memoryPrompt() +
                phoneTools.prompt + handsetTools.prompt +
                box.prompt +
                (if ((hasCamera || capturePhoto != null) && box.tools.isNotEmpty()) PHOTO_PROMPT else "") +
                (if (note.isNotBlank()) " $note" else "") +
                if (c.instructions.isNotBlank()) " " + c.instructions else ""
        val functions = allSpecs.map(::functionTool)
        val geminiFunctions = allSpecs.map(::geminiFunction)
        LiveToolset(system, functions, geminiFunctions) { rawName, input, latestFrame ->
            withContext(ioDispatcher) {
                val name = rawName.removePrefix("$NAMESPACE.").removePrefix("${NAMESPACE}__")
                val turn = Turn(
                    box,
                    photo = latestFrame,
                    glasses = described,
                    capturePhoto = capturePhoto,
                    cameraAction = cameraAction,
                    apps = apps
                )
                turn.appNames.putAll(seed.appNames)
                val out = runTool(name, input, turn)
                LiveToolOutcome(
                    out,
                    if (name == PHOTO_TOOL && !out.isError) turn.photo else null,
                    turn.remembered,
                    turn.actions
                )
            }
        }
    }

    private fun ready(): AssistantConfig =
        config().also { check(it.hasModel) { "no API key is set" } }

    /** One answer from the provider, through the API that can [search] and take [audio] when asked to. */
    private suspend fun ask(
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
            c.provider == Provider.CLAUDE -> claude(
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

            c.provider == Provider.CHATGPT -> responses(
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

            (search || audio != null) && c.provider.search == WebSearch.GEMINI -> gemini(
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

            search && c.provider.search == WebSearch.RESPONSES -> responses(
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

            else -> openAi(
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

    private suspend fun write(
        c: AssistantConfig,
        model: String,
        system: String,
        text: String,
        tokens: Int
    ): String = when (c.provider) {
        Provider.CLAUDE -> claude(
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

        Provider.CHATGPT -> responses(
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

        else -> openAi(c, model, system, emptyList(), text, null, null, tokens, null)
    }.trim().also { check(it.isNotEmpty()) { "the model gave an empty answer" } }

    /** What the model knows of the wearer, and how to keep it. */
    private fun memoryPrompt(): String {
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

    /** A tool run for the model: remember or forget, or one of the person's servers'. What it is told back. */
    private suspend fun runTool(name: String, arguments: JsonObject, turn: Turn): ToolResult {
        turn.toolsRan = true
        val input = wholeNumbers(arguments) as JsonObject
        val cameraAction = CameraAction.entries.firstOrNull { it.tool == name }
        if (name == PHOTO_TOOL || cameraAction != null) {
            val result = if (turn.cameraRequested) ToolResult(
                "a camera request was already made for this question; use that result",
                true
            ) else {
                turn.cameraRequested = true
                try {
                    if (cameraAction != null) {
                        val perform =
                            checkNotNull(turn.cameraAction) { "camera commands are not available for this question" }
                        if (perform(cameraAction)) ToolResult(
                            "the glasses confirmed ${cameraAction.confirmed}; do not describe the scene",
                            false
                        )
                        else ToolResult(
                            "the glasses did not confirm ${cameraAction.title}; do not report success",
                            true
                        )
                    } else {
                        val capture =
                            checkNotNull(turn.capturePhoto) { "the glasses camera is not available for this question" }
                        turn.photo = capture()
                        if (turn.photo == null) ToolResult(
                            "no photo arrived from the glasses; do not guess what the wearer sees",
                            true
                        )
                        else ToolResult("the glasses photo is attached", false)
                    }
                } catch (cancel: CancellationException) {
                    throw cancel
                } catch (error: Exception) {
                    ToolResult(
                        error.message ?: "the glasses could not complete the camera request",
                        true
                    )
                }
            }
            if (cameraAction != null) turn.actions += ToolAction(
                "Glasses",
                cameraAction.title,
                !result.isError,
                kind = cameraAction.tool
            )
            return result
        }
        if (turn.canEnd && name == END_TOOL) {
            turn.ends = true
            return ToolResult("the glasses stop listening after your answer", false)
        }
        if (name == "remember") {
            val fact = VisorJson.decodeFromJsonElement<Fact>(input).fact.trim()
            if (fact.isEmpty()) return ToolResult("nothing to remember", true)
            diary.remember(fact)
            turn.remembered += fact
            return ToolResult("kept", false)
        }
        if (name == "forget") {
            return if (diary.forget(VisorJson.decodeFromJsonElement<Fact>(input).id) != null) ToolResult(
                "forgotten",
                false
            ) else ToolResult("no such fact", true)
        }
        (phoneTools.run(name, input) ?: handsetTools.run(name, input))?.let { (result, action) ->
            action?.let(turn.actions::add)
            return result
        }
        val glasses = turn.glasses
        if (glasses != null) glasses.tools.find { it.short == name }
            ?.let { return glasses.call(it.full, input) }
        turn.box.find(name)?.let { tool ->
            val (result, action) = hub.call(tool, input, turn.photo)
            action?.let(turn.actions::add)
            return result
        }
        val app = turn.appNames[name] ?: return ToolResult("unknown tool", true)
        val result = app.run(input)
        turn.actions += ToolAction(app.app, app.name, !result.isError)
        return result
    }

    /** A server's tool, described for the model with where it comes from. */
    private fun ExposedTool.help(): String =
        ("[${server.name}] " + (if (tool.title.isNotEmpty()) "${tool.title}. " else "") + tool.description).take(
            MAX_TOOL_HELP
        )

    /** The camera actions the model may take: with the camera off, only a stop. */
    private fun cameraTools(c: AssistantConfig) =
        CameraAction.entries.filter { c.vision || it == CameraAction.STOP_RECORDING }

    /** Every tool [turn] offers the model, as name, help and input schema, in the order it sees them. */
    private fun specs(c: AssistantConfig, turn: Turn): List<ToolSpec> = buildList {
        add(ToolSpec("remember", REMEMBER_HELP, schema("fact", FACT_HELP)))
        add(ToolSpec("forget", FORGET_HELP, schema("id", "The fact's id.")))
        if (turn.canEnd) add(ToolSpec(END_TOOL, END_HELP, NO_INPUT))
        if (turn.capturePhoto != null) add(ToolSpec(PHOTO_TOOL, PHOTO_HELP, NO_INPUT))
        if (turn.cameraAction != null) cameraTools(c).forEach {
            add(
                ToolSpec(
                    it.tool,
                    it.help,
                    NO_INPUT
                )
            )
        }
        addAll(phoneTools.tools)
        addAll(handsetTools.tools)
        turn.box.tools.forEach { add(ToolSpec(it.name, it.help(), it.tool.schema)) }
        turn.glasses?.tools?.forEach { add(ToolSpec(it.short, it.help, it.schema)) }
        // Apps' tools come last; one named like a tool above gets a "_" more, as two apps' tools do.
        val taken = mapTo(HashSet()) { it.name }
        turn.apps.forEach { app ->
            val name = generateSequence(app.name) { it + "_" }.first(taken::add)
            turn.appNames[name] = app
            add(ToolSpec(name, app.help, app.schema))
        }
    }

    private suspend fun claude(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        tokens: Int,
        webSearch: Boolean,
        turn: Turn?,
    ): String {
        val messages = messagesOf(past)
        messages += element(
            PartsMessage(
                "user",
                listOfNotNull(
                    image?.let { element(ClaudeImage(base64(it))) },
                    element(TextPart(question))
                )
            )
        )
        val tools = buildList {
            if (webSearch) add(element(ClaudeSearch(maxUses = 2)))
            turn?.let { specs(c, it) }.orEmpty()
                .mapTo(this) { element(ClaudeTool(it.name, it.help, it.schema)) }
        }
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            // Current models think before they answer, and the thinking counts toward max_tokens.
            val body = ClaudeRequest(
                model,
                tokens + THINKING_TOKENS,
                system,
                messages,
                tools.ifEmpty { null })
            val answer = VisorJson.decodeFromString<ClaudeAnswer>(
                post(
                    "$ANTHROPIC_API/messages",
                    anthropicHeaders(c.apiKey),
                    VisorJson.encodeToString(body)
                )
            )
            val blocks = answer.content.map { VisorJson.decodeFromJsonElement<ClaudeBlock>(it) }
            // With web search the answer is split into several text blocks around the citations.
            val text = blocks.filter { it.type == "text" }.joinToString("") { it.text }
            if (text.isNotBlank()) said = text
            val uses = blocks.filter { it.type == "tool_use" }
            check(said.isNotBlank() || answer.stopReason != "max_tokens") { "the model used its whole answer thinking" }
            if (answer.stopReason != "tool_use" || uses.isEmpty() || turn == null) return said
            messages += element(PartsMessage("assistant", answer.content))
            val results = uses.map { use ->
                val out =
                    runTool(use.name, use.input as? JsonObject ?: JsonObject(emptyMap()), turn)
                val result = if (use.name == PHOTO_TOOL && !out.isError) {
                    JsonArray(
                        listOf(
                            element(TextPart(out.text)),
                            element(ClaudeImage(base64(checkNotNull(turn.photo))))
                        )
                    )
                } else JsonPrimitive(out.text)
                element(ClaudeToolResult(use.id, result, if (out.isError) true else null))
            }
            messages += element(PartsMessage("user", results))
        }
        return said
    }

    private suspend fun openAi(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        audio: ByteArray?,
        tokens: Int,
        turn: Turn?,
        searchTool: String? = null,
    ): String {
        val messages = messagesOf(past).apply { add(0, element(TextMessage("system", system))) }
        messages += if (image == null && audio == null) element(
            TextMessage(
                "user",
                question
            )
        ) else element(
            PartsMessage(
                "user",
                listOfNotNull(
                    element(TextPart(question)),
                    audio?.let { element(InputAudio(base64(it))) },
                    image?.let { element(ChatImage(dataUrl(it))) })
            ),
        )
        val headers =
            if (c.apiKey.isBlank()) emptyMap() else mapOf("Authorization" to "Bearer ${c.apiKey}")
        val url = c.api.trimEnd('/') + "/chat/completions"
        var tools: List<JsonElement>? = buildList {
            searchTool?.let { add(element(Typed(it))) }
            turn?.let { specs(c, it) }.orEmpty().mapTo(this) {
                element(
                    ChatTool(
                        ChatTool.Function(
                            it.name,
                            it.help,
                            withoutDialect(it.schema)
                        )
                    )
                )
            }
        }.ifEmpty { null }
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            val answer = try {
                send(url, headers, ChatRequest(model, messages, tools, tokens))
            } catch (error: IllegalStateException) {
                // A server without tools refuses the field; then the conversation goes on without memory. The person's
                // own tools are never dropped unseen: their refusal is the answer's error.
                // With search on, a refusal may be the search's own: answer() asks again without it.
                if (searchTool != null || tools == null || turn?.box?.tools.orEmpty()
                        .isNotEmpty() || !TOOLS_REFUSED.containsMatchIn(error.message.orEmpty())
                ) throw error
                tools = null
                if (turn?.capturePhoto != null) messages += element(TextMessage("system", NO_PHOTO))
                if (turn?.cameraAction != null) messages += element(
                    TextMessage(
                        "system",
                        "Camera commands are unavailable for this answer. If the wearer asked for a camera action, explain " +
                                "that this model cannot use camera tools. Otherwise answer normally. Do not claim a camera action succeeded."
                    )
                )
                send(url, headers, ChatRequest(model, messages, null, tokens))
            }
            val choice = answer.choices.first()
            val message = requireNotNull(choice.message) { "the model answered without a message" }
            val reply = VisorJson.decodeFromJsonElement<ChatSaid>(message)
            val text =
                reply.content.ifBlank { reply.audio?.transcript.orEmpty() }.replace(THINKING, "")
            check(text.isNotBlank() || choice.finishReason != "length") { "the model used its whole answer thinking" }
            if (text.isNotBlank()) said = text
            if (reply.toolCalls.isNullOrEmpty() || turn == null) return said
            check(tools != null) { "the model requested a tool after tools were disabled" }
            messages += message
            var photo: ByteArray? = null
            for (call in reply.toolCalls) {
                val out = runTool(call.function.name, argumentsOf(call.function.arguments), turn)
                messages += element(ChatToolResult(call.id, out.text))
                if (call.function.name == PHOTO_TOOL && !out.isError) photo = turn.photo
            }
            photo?.let {
                messages += element(
                    PartsMessage(
                        "user",
                        listOf(
                            element(TextPart("The current view from the glasses.")),
                            element(ChatImage(dataUrl(it)))
                        )
                    )
                )
            }
        }
        return said
    }

    /**
     * The Responses API: OpenAI's and Grok's way to search the web, and the only way to the ChatGPT plan. Nothing is
     * stored on the server, so each round carries the whole exchange, the model's own output items included.
     */
    private suspend fun responses(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        audio: ByteArray?,
        tokens: Int,
        search: Boolean,
        turn: Turn?,
    ): String {
        val input = messagesOf(past)
        input += element(PartsMessage("user", inputContent(question, image, audio)))
        val functions = turn?.let { specs(c, it) }.orEmpty().map(::functionTool)
        // The plan takes functions grouped in a namespace; should it refuse that, they go as a plain list.
        val plan = c.provider == Provider.CHATGPT
        fun tools() = buildList {
            if (search) add(element(Typed("web_search")))
            if (functions.isEmpty()) return@buildList
            if (plan && PLAN_FLAT !in refused) add(
                element(
                    ToolNamespace(
                        NAMESPACE,
                        "Visor's tools on the glasses and the phone.",
                        functions
                    )
                )
            )
            else functions.mapTo(this) { element(it) }
        }

        fun body() = ResponsesRequest(model, system, input, tools().ifEmpty { null })
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            val answer = try {
                respond(c, body(), tokens)
            } catch (error: IllegalStateException) {
                if (!plan || PLAN_FLAT in refused || functions.isEmpty() || !NAMESPACE_REFUSED.containsMatchIn(
                        error.message.orEmpty()
                    )
                ) throw error
                refused += PLAN_FLAT
                respond(c, body(), tokens)
            }
            val items = answer.output.map { VisorJson.decodeFromJsonElement<ResponseItem>(it) }
            val text = items.filter { it.type == "message" }.flatMap { it.content }
                .filter { it.type == "output_text" }
                .joinToString("") { it.text }.replace(THINKING, "")
            if (text.isNotBlank()) said = text
            val calls = items.filter { it.type == "function_call" }
            check(said.isNotBlank() || calls.isNotEmpty() || answer.status != "incomplete") { "the model used its whole answer thinking" }
            if (calls.isEmpty() || turn == null) return said
            input += answer.output
            var photo: ByteArray? = null
            for (call in calls) {
                // A function from the namespace may come back named with it.
                val name = call.name.removePrefix("$NAMESPACE.").removePrefix("${NAMESPACE}__")
                val out = runTool(name, argumentsOf(call.arguments), turn)
                input += element(FunctionOutput(call.callId, out.text))
                if (name == PHOTO_TOOL && !out.isError) photo = turn.photo
            }
            photo?.let {
                input += element(
                    PartsMessage(
                        "user",
                        inputContent("The current view from the glasses.", it)
                    )
                )
            }
        }
        return said
    }

    /**
     * One Responses API call, with a key or paid by the ChatGPT plan. A short think keeps a spoken answer quick, and
     * its encrypted reasoning comes back for the next round; a model that does not reason refuses both, and is then
     * asked without them.
     */
    private suspend fun respond(
        c: AssistantConfig,
        body: ResponsesRequest,
        tokens: Int
    ): ResponsesAnswer {
        val plan = c.provider == Provider.CHATGPT
        val url = c.api.trimEnd('/') + "/responses"
        val key = (if (plan) "plan " else "$url ") + body.model
        val call: suspend (ResponsesRequest) -> ResponsesAnswer =
            if (plan) chatGpt::respond else { b ->
                VisorJson.decodeFromString(
                    post(
                        url,
                        bearerHeaders(c.apiKey),
                        VisorJson.encodeToString(b)
                    )
                )
            }
        // The plan takes no length limit; it sets its own.
        val plain = if (plan) body else body.copy(maxOutputTokens = tokens + THINKING_TOKENS)
        if (key in refused) return call(plain)
        return try {
            call(
                plain.copy(
                    reasoning = ResponsesRequest.Reasoning("low"),
                    include = listOf("reasoning.encrypted_content")
                )
            )
        } catch (error: IllegalStateException) {
            if (!REASONING_REFUSED.containsMatchIn(error.message.orEmpty())) throw error
            refused += key
            call(plain)
        }
    }

    /** Responses API content: the text, and the glasses' audio and photo when there are any. */
    private fun inputContent(
        text: String,
        image: ByteArray?,
        audio: ByteArray? = null
    ): List<JsonElement> = listOfNotNull(
        element(InputText(text)),
        audio?.let { element(InputAudio(base64(it))) },
        image?.let { element(InputImage(dataUrl(it))) },
    )

    /**
     * Gemini's own API, the one with Google Search and native audio. Search and Visor's tools go together from Gemini 3,
     * the model's turns going back exactly as they came, with their thought signatures; an older model refuses the pair,
     * and answer() then asks without search.
     */
    private suspend fun gemini(
        c: AssistantConfig,
        model: String,
        system: String,
        past: List<Exchange>,
        question: String,
        image: ByteArray?,
        audio: ByteArray?,
        tokens: Int,
        search: Boolean,
        turn: Turn?,
    ): String {
        val id = model.removePrefix("models/")
        val url = "$GEMINI_API/models/$id:generateContent"
        val headers = mapOf("x-goog-api-key" to c.apiKey)
        val contents = past.flatMapTo(ArrayList<JsonElement>()) {
            listOf(
                element(GeminiTurn(listOf(GeminiPart(it.asked())), "user")),
                element(GeminiTurn(listOf(GeminiPart(it.told())), "model"))
            )
        }
        contents += element(
            GeminiTurn(
                listOfNotNull(
                    image?.let(::geminiImage),
                    audio?.let { GeminiPart(inlineData = GeminiData("audio/wav", base64(it))) },
                    GeminiPart(question)
                ), "user"
            )
        )
        val functions = turn?.let { specs(c, it) }.orEmpty().map(::geminiFunction)
        val tools = listOfNotNull(
            if (search) GeminiTool(googleSearch = Empty()) else null,
            if (functions.isEmpty()) null else GeminiTool(functionDeclarations = functions),
        )
        // Gemini 2 thinks as it sees fit; from Gemini 3 a level keeps a spoken answer quick.
        val thinkingKey = "gemini $id"
        val levels = !id.startsWith("gemini-2") && thinkingKey !in refused
        var said = ""
        repeat(MAX_TOOL_ROUNDS) {
            val body = GeminiRequest(
                GeminiTurn(listOf(GeminiPart(system))),
                contents,
                GeminiRequest.Config(tokens + THINKING_TOKENS),
                tools.ifEmpty { null },
                if (functions.isEmpty()) null else GeminiRequest.ToolConfig(
                    includeServerSideToolInvocations = if (search) true else null
                ),
            )

            suspend fun ask(b: GeminiRequest) = VisorJson.decodeFromString<GeminiAnswer>(
                post(
                    url,
                    headers,
                    VisorJson.encodeToString(b)
                )
            )

            val answer = if (!levels || thinkingKey in refused) ask(body) else try {
                ask(
                    body.copy(
                        generationConfig = body.generationConfig.copy(
                            thinkingConfig = GeminiThinking(
                                "low"
                            )
                        )
                    )
                )
            } catch (error: IllegalStateException) {
                if (!REASONING_REFUSED.containsMatchIn(error.message.orEmpty())) throw error
                refused += thinkingKey
                ask(body)
            }
            val candidate = answer.candidates.firstOrNull()
                ?: error("the model gave no answer" + (answer.promptFeedback?.let { " (${it.blockReason})" }
                    ?: ""))
            val parts =
                candidate.content?.let { VisorJson.decodeFromJsonElement<GeminiSaid>(it) }?.parts.orEmpty()
            val text = parts.filter { !it.thought }.joinToString("") { it.text }
            if (text.isNotBlank()) said = text
            val calls = parts.mapNotNull { it.functionCall }
            check(said.isNotBlank() || calls.isNotEmpty() || candidate.finishReason != "MAX_TOKENS") { "the model used its whole answer thinking" }
            if (calls.isEmpty() || turn == null) return said
            contents += checkNotNull(candidate.content)
            val results = ArrayList<GeminiPart>()
            var photo: ByteArray? = null
            for (call in calls) {
                val out = runTool(call.name, call.arguments, turn)
                results += GeminiPart(functionResponse = GeminiResult(call, out))
                if (call.name == PHOTO_TOOL && !out.isError) photo = turn.photo
            }
            photo?.let { results += geminiImage(it) }
            contents += element(GeminiTurn(results, "user"))
        }
        return said
    }

    private fun geminiImage(image: ByteArray) =
        GeminiPart(inlineData = GeminiData("image/jpeg", base64(image)))

    /** What a server refused (a model's reasoning setting, the plan's namespaces), left out until Visor restarts. */
    private val refused = Collections.synchronizedSet(HashSet<String>())

    /**
     * A reasoning model otherwise spends the whole answer thinking (LM Studio, llama.cpp), or refuses tools on this API
     * (OpenAI's GPT-6), so reasoning_effort goes out as none; a model without reasoning refuses the field. OpenAI's newer
     * models, and servers relaying them (Azure, a proxy), want max_completion_tokens. The first answer finds out which,
     * and that is kept for the address and model.
     */
    private suspend fun send(
        url: String,
        headers: Map<String, String>,
        body: ChatRequest
    ): ChatAnswer {
        val key = url + " " + body.model
        val known = store.fields(key)
        // Every OpenAI model takes max_completion_tokens.
        var f = known ?: Fields(reasoningOff = true, completionTokens = "api.openai.com" in url)
        while (true) {
            try {
                val answer = VisorJson.decodeFromString<ChatAnswer>(
                    post(
                        url,
                        headers,
                        VisorJson.encodeToString(shaped(body, f))
                    )
                )
                // A model that cannot stop thinking (Gemini's Pro models) spends a spoken answer's tokens on it.
                if (known == null && !f.reasoningOff && !f.thinks && thoughtOnly(answer)) {
                    f = f.copy(thinks = true)
                    continue
                }
                return answer.also { if (f != known) store.keep(key, f) }
            } catch (error: IllegalStateException) {
                val why = error.message.orEmpty()
                f = when {
                    // Not every server names the field: Google answers "Request contains an invalid argument".
                    known == null && f.reasoningOff && ("reasoning" in why || "answered 400:" in why) -> f.copy(
                        reasoningOff = false
                    )

                    known == null && !f.completionTokens && "max_completion_tokens" in why -> f.copy(
                        completionTokens = true
                    )

                    else -> throw error
                }
            }
        }
    }

    private fun thoughtOnly(answer: ChatAnswer): Boolean {
        val choice = answer.choices.firstOrNull() ?: return false
        val said = VisorJson.decodeFromJsonElement<ChatSaid>(choice.message ?: return false)
        return choice.finishReason == "length" && said.content.replace(THINKING, "")
            .isBlank() && said.toolCalls == null
    }

    private fun shaped(body: ChatRequest, f: Fields): ChatRequest {
        val room = if (f.thinks) (body.maxTokens ?: 0) + THINKING_TOKENS else body.maxTokens
        return body.copy(
            maxTokens = if (f.completionTokens) null else room,
            maxCompletionTokens = if (f.completionTokens) room else null,
            reasoningEffort = if (f.reasoningOff) "none" else null,
        )
    }

    /** The answer's text. */
    private suspend fun post(url: String, headers: Map<String, String>, body: String): String {
        // A local model reading a picture can take a while; each turn still has its own budget above.
        val (code, text) = http.within(5_000, 45_000).call(
            url,
            mapOf("content-type" to "application/json") + headers,
            body.toByteArray()
        ).read { it.code to it.text() }
        if (code !in 200..299) throw ModelRefused(
            code,
            errorMessage(text) ?: text.take(200),
            refusalOf(code, text)
        )
        return text
    }

    private fun base64(bytes: ByteArray): String = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun dataUrl(jpeg: ByteArray) = "data:image/jpeg;base64," + base64(jpeg)

    private fun functionTool(t: ToolSpec) = FunctionTool(t.name, t.help, withoutDialect(t.schema))

    private fun geminiFunction(t: ToolSpec) = GeminiFunction(t.name, t.help, geminiSchema(t.schema))

    // Some servers refuse a schema that names its own dialect.
    private fun withoutDialect(schema: JsonObject) = JsonObject(schema - "\$schema")

    private companion object {
        // A long note's summary and its list, with room to spare.
        const val NOTE_TOKENS = 1500
        const val AUDIO_PROMPT =
            " The wearer's spoken question is attached as audio from the glasses' microphone. It may " +
                    "begin with the wake phrase \"Hey Meta\"; ignore the wake phrase and answer what follows, in the language the wearer spoke."
        const val AUDIO_TURN_TEXT = "Answer what the wearer says in this audio."
        val CAMERA_WORD_SPACES = Regex("[\\s\\p{Z}]+")
        val CAMERA_WAKE_PREFIX = Regex("^hey meta(?:, ?| )")

        fun cameraKeyword(question: String, locale: Locale): CameraAction? {
            if (locale.language != "vi" && locale.language != "en") return null
            val words = Normalizer.normalize(question, Normalizer.Form.NFC).lowercase(Locale.ROOT)
                .trim().trimEnd('.', '!').trim().replace(CAMERA_WORD_SPACES, " ")
                .replace(CAMERA_WAKE_PREFIX, "")
            return when (words) {
                "chụp", "chụp ảnh", "chụp hình", "take photo", "take a photo", "take picture", "take a picture" -> CameraAction.TAKE_PHOTO
                "quay video", "quay phim", "bắt đầu quay video", "bắt đầu quay phim", "record video", "record a video",
                "start recording", "start recording video" -> CameraAction.RECORD_VIDEO

                "quay hyperlapse", "bắt đầu quay hyperlapse", "record hyperlapse", "start hyperlapse",
                "start recording hyperlapse" -> CameraAction.RECORD_HYPERLAPSE

                "dừng quay", "dừng quay video", "dừng quay phim", "dừng quay hyperlapse", "stop recording",
                "stop recording video", "stop recording hyperlapse", "stop hyperlapse" -> CameraAction.STOP_RECORDING

                else -> null
            }
        }

        /** Thinking a server left inline in the answer. */
        val THINKING = Regex("(?s)<think>.*?</think>")

        /** Visor's note on past answers, should the model copy it into its own. */
        val VISOR_NOTE = Regex("""\s*\[Visor:[^\]]*]""")
        val TOOLS_REFUSED = Regex("tool|function", RegexOption.IGNORE_CASE)

        // A request the server turned down as written, not a key, a limit or an outage.
        val SEARCH_REFUSED = Regex("^the model answered (400|404|422):")
        val REASONING_REFUSED =
            Regex("reasoning|encrypted|include|thinking", RegexOption.IGNORE_CASE)
        val NAMESPACE_REFUSED = Regex("namespace", RegexOption.IGNORE_CASE)
        const val NAMESPACE = "visor"
        const val PLAN_FLAT = "plan flat tools"
        const val GEMINI_API = "https://generativelanguage.googleapis.com/v1beta"

        /** The search tool a server runs inside a Chat Completions request. */
        fun chatSearch(provider: Provider): String? = when (provider.search) {
            WebSearch.OPENROUTER -> "openrouter:web_search"
            WebSearch.GROQ -> "browser_search"
            else -> null
        }

        // A searched answer's citations: "([site](url))", "[1](url)", "[[1]](url)", then any link or address left.
        private val CITED = Regex("""\s*\(\s*\[[^\]]*]\([^)]*\)\s*\)|\s*\[\[?\d+]?]\([^)]*\)""")
        private val LINK = Regex("""\[([^\]]+)]\(https?://[^)]*\)""")
        private val ADDRESS = Regex("""\s*\(?https?://[^\s)]+\)?""")

        /** A searched answer as words to say: the sources it cites go, the words stay. */
        fun spoken(text: String): String =
            text.replace(CITED, "").replace(LINK, "$1").replace(ADDRESS, "")
                .replace(Regex("[ \\t]{2,}"), " ").replace(Regex(" +([.,;:!?])"), "$1")

        private val GEMINI_KEYS = setOf(
            "type",
            "format",
            "description",
            "nullable",
            "enum",
            "properties",
            "required",
            "items",
            "anyOf",
            "minimum",
            "maximum",
            "minItems",
            "maxItems",
            "minLength",
            "maxLength",
            "pattern",
        )

        /**
         * A tool's JSON Schema in the OpenAPI subset Gemini reads: unknown keywords go, a ["x", "null"] type becomes
         * nullable x, a const an enum. Null for a tool without inputs, which Gemini wants with no parameters at all.
         */
        fun geminiSchema(schema: JsonObject, top: Boolean = true): JsonObject? {
            val out = LinkedHashMap<String, JsonElement>()
            val type = schema["type"]
            if (type is JsonArray) {
                val kinds = type.map(::textOf)
                kinds.firstOrNull { it != "null" }?.let { out["type"] = JsonPrimitive(it) }
                if ("null" in kinds) out["nullable"] = JsonPrimitive(true)
            } else if (type is JsonPrimitive && type.isString) out["type"] = type
            schema["const"]?.let { out["enum"] = JsonArray(listOf(JsonPrimitive(textOf(it)))) }
            for ((key, value) in schema) {
                if (key !in GEMINI_KEYS || key == "type") continue
                when (key) {
                    "properties" -> (value as? JsonObject).orEmpty()
                        .mapNotNull { (name, p) ->
                            (p as? JsonObject)?.let {
                                geminiSchema(
                                    it,
                                    false
                                )
                            }?.let { name to it }
                        }
                        .takeIf { it.isNotEmpty() }
                        ?.let { out["properties"] = JsonObject(it.toMap()) }

                    "items" -> (value as? JsonObject)?.let { geminiSchema(it, false) }
                        ?.let { out["items"] = it }

                    "anyOf" -> (value as? JsonArray).orEmpty()
                        .mapNotNull { one -> (one as? JsonObject)?.let { geminiSchema(it, false) } }
                        .takeIf { it.isNotEmpty() }?.let { out["anyOf"] = JsonArray(it) }
                    // Gemini's enums are strings.
                    "enum" -> (value as? JsonArray)?.let { a ->
                        out["enum"] = JsonArray(a.map { JsonPrimitive(textOf(it)) })
                    }

                    else -> out[key] = value
                }
            }
            val props = out["properties"] as? JsonObject
            (out["required"] as? JsonArray)?.let { r ->
                val kept = r.filter { props != null && textOf(it) in props }
                if (kept.isNotEmpty()) out["required"] = JsonArray(kept) else out.remove("required")
            }
            if (top && props == null) return null
            if (props == null && out["type"] == JsonPrimitive("object")) out.remove("required")
            return JsonObject(out)
        }

        private fun textOf(value: JsonElement) =
            if (value is JsonPrimitive) value.content else value.toString()

        const val MAX_EXCHANGES = 12

        // A tool often looks something up, acts, then answers: room for a few of those.
        const val MAX_TOOL_ROUNDS = 6
        const val MAX_TOOL_HELP = 1_024
        const val GLASSES_TOKENS = 400
        const val THINKING_TOKENS = 4_000
        const val PHONE_TOKENS = 900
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
        const val REMEMBER_HELP = "Keep a lasting fact about the wearer for later conversations."
        const val FORGET_HELP =
            "Drop a fact you remember that is wrong or outdated, or that the wearer asks you to forget."
        const val FACT_HELP =
            "One short sentence addressed to the wearer, in their language, e.g. \"Your sister is called Giulia.\""
        const val END_TOOL = "end_conversation"
        const val PHOTO_TOOL = "look_at_view"
        const val NO_PHOTO =
            "This model cannot see what the wearer sees. If the question needs it, say so briefly."
        const val PHOTO_HELP =
            "Look at what the wearer sees through the glasses. Use it when their question " +
                    "needs the current view, such as identifying something, reading text or describing their surroundings. " +
                    "Do not use it for general knowledge or a request just to take a photo. The result includes the image; answer from it. " +
                    "For a photo to keep, use take_photo instead. At most one camera request per question."
        const val END_HELP =
            "After each answer the glasses keep listening for another question. Call this when the wearer is " +
                    "done: they say no, that's all, thanks, stop or goodbye, or they turn down what you offered. The glasses then " +
                    "stop listening after this answer. Still answer, in a few words."
        val NO_INPUT = InputSchema.of()
        const val END_PROMPT =
            " After each answer the glasses keep listening. When the wearer thanks you, says goodbye, " +
                    "says they need nothing more or turns down what you offered, call end_conversation and answer in a few words."

        fun schema(field: String, help: String) =
            InputSchema.of(field to InputSchema.text(help), required = listOf(field))
    }
}

// A tool takes the glasses' photo by a placeholder; McpHub puts the photo in its place.
private val PHOTO_PROMPT =
    " When a glasses photo is available, hand it to a tool by writing \"$PHOTO_BASE64\" as " +
            "that argument's value for the JPEG as base64, or \"$PHOTO_DATA_URL\" for it as a data URL; Visor puts the photo there."
