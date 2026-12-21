package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.ModelHttp.Companion.NAMESPACE
import com.macedonga.visor.data.assistant.TurnTools.Companion.PHOTO_TOOL
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.Toolbox
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.ModelRefused
import com.macedonga.visor.domain.model.assistant.NoteSummary
import io.ktor.client.HttpClient
import java.text.Normalizer
import java.util.Collections
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject

/** The model behind the assistant. The conversation comes with each question, from the diary; tools from [hub], [phone] and [handset]. */
class ModelConversation(
    private val store: DefaultAssistantConfigRepository,
    diary: DefaultDiaryRepository,
    private val hub: DefaultMcpRepository,
    phone: Phone,
    private val appTools: AppTools,
    chatGpt: DefaultChatGptRepository,
    /** The phone's own things, also for the actions the glasses leave to the phone. */
    internal val handset: Handset,
    http: HttpClient,
    private val ioDispatcher: CoroutineDispatcher,
) {
    private val memory = WearerMemory(diary)
    private val phoneTools = PhoneTools(phone)
    private val handsetTools = HandsetTools(handset) { messaging }
    private val tools = TurnTools(memory, hub, phoneTools, handsetTools)
    private val prompts = ConversationPrompts(memory, phoneTools, handsetTools)
    private val providers = ModelHttp(http).let { h ->
        // What a server refused (a model's reasoning setting, the plan's namespaces), left out until Visor restarts.
        val refused = Collections.synchronizedSet(HashSet<String>())
        ProviderRouter(
            ClaudeClient(h, tools),
            ChatCompletionsClient(store, h, tools),
            ResponsesClient(chatGpt, h, tools, refused),
            GeminiClient(h, tools, refused),
        )
    }
    private val writing = ModelWriting(providers)

    /** The phone's notifications, for the message tools; the assistant sets it. */
    @Volatile
    var messaging: Messaging? = null

    private fun config() = store.config.value

    /** The wearer's own wake phrase, when one is enrolled on the glasses. */
    @Volatile
    var wakePhrase: String? = null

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
            cameraKeyword(question, locale)?.takeIf { it in tools.cameraTools(config()) }
        } else null
        if (keyword != null) {
            val turn = Turn(Toolbox(emptyList(), ""), cameraAction = cameraAction)
            val result = tools.run(keyword.tool, JsonObject(emptyMap()), turn)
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
        val turn = Turn(
            toolbox(),
            image,
            glasses?.described(),
            canEnd,
            capturePhoto,
            cameraAction,
            appTools.tools()
        )
        val baseSystem = prompts.answer(audience, locale, canEnd, turn.box, image != null || capturePhoto != null)

        fun systemFor(withAudio: Boolean) = baseSystem +
                (if (withAudio) prompts.audio(wakePhrase) else "") +
                prompts.tail(note, c.instructions)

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
                providers.ask(c, sys, recent, q, image, wav, tokens, withSearch, turn)
            } catch (error: IllegalStateException) {
                // A model that refuses the search still answers without it, and the settings say so. Not after a tool ran:
                // asking again would run it twice.
                if (!withSearch || turn.toolsRan || (error as? ModelRefused)?.why != null || !SEARCH_REFUSED.containsMatchIn(
                        error.message.orEmpty()
                    )
                ) throw error
                providers.ask(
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
        writing.phrase(ready(), what, locale)
    }

    /** A day's lines for the diary, in [locale]'s language, from [exchanges] in order; with the lines' own model if one is set. */
    suspend fun dayLines(exchanges: String, locale: Locale): String = withContext(ioDispatcher) {
        writing.dayLines(ready(), exchanges, locale)
    }

    /** A voice note's title, summary and action items, in [locale]'s language, from its [transcript]. */
    suspend fun noteSummary(transcript: String, locale: Locale): NoteSummary =
        withContext(ioDispatcher) {
            writing.noteSummary(ready(), transcript, locale)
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
        val box = toolbox()
        val apps = appTools.tools()
        val described = glasses?.described()
        val seed = Turn(
            box,
            glasses = described,
            capturePhoto = capturePhoto,
            cameraAction = cameraAction,
            apps = apps
        )
        val allSpecs = tools.specs(c, seed)
        val system = prompts.live(locale, box, hasCamera || capturePhoto != null, note, c.instructions)
        val functions = allSpecs.map(ToolSpec::functionTool)
        val geminiFunctions = allSpecs.map(ToolSpec::geminiFunction)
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
                val out = tools.run(name, input, turn)
                LiveToolOutcome(
                    out,
                    if (name == PHOTO_TOOL && !out.isError) turn.photo else null,
                    turn.remembered,
                    turn.actions
                )
            }
        }
    }

    // The tools never stand in the way of an answer: without them the model still answers.
    private suspend fun toolbox(): Toolbox = try {
        hub.toolbox()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        Toolbox(emptyList(), "")
    }

    private fun ready(): AssistantConfig =
        config().also { check(it.hasModel) { "no API key is set" } }

    internal companion object {
        const val AUDIO_TURN_TEXT = "Answer what the wearer says in this audio."
        val CAMERA_WORD_SPACES = Regex("[\\s\\p{Z}]+")
        val CAMERA_WAKE_PREFIX = Regex("^hey meta(?:, ?| )")

        /** A camera command said in so many words, in English or Vietnamese, which the glasses act on without the model. */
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

        /** Visor's note on past answers, should the model copy it into its own. */
        val VISOR_NOTE = Regex("""\s*\[Visor:[^\]]*]""")

        // A request the server turned down as written, not a key, a limit or an outage.
        val SEARCH_REFUSED = Regex("^the model answered (400|404|422):")

        // A searched answer's citations: "([site](url))", "[1](url)", "[[1]](url)", then any link or address left.
        private val CITED = Regex("""\s*\(\s*\[[^\]]*]\([^)]*\)\s*\)|\s*\[\[?\d+]?]\([^)]*\)""")
        private val LINK = Regex("""\[([^\]]+)]\(https?://[^)]*\)""")
        private val ADDRESS = Regex("""\s*\(?https?://[^\s)]+\)?""")

        /** A searched answer as words to say: the sources it cites go, the words stay. */
        fun spoken(text: String): String =
            text.replace(CITED, "").replace(LINK, "$1").replace(ADDRESS, "")
                .replace(Regex("[ \\t]{2,}"), " ").replace(Regex(" +([.,;:!?])"), "$1")

        const val MAX_EXCHANGES = 12
        const val GLASSES_TOKENS = 400
        const val PHONE_TOKENS = 900
    }
}
