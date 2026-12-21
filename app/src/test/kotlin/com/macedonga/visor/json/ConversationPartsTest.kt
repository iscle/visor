package com.macedonga.visor.json

import com.macedonga.visor.OwnDisk
import com.macedonga.visor.data.assistant.AppTool
import com.macedonga.visor.data.assistant.Audience
import com.macedonga.visor.data.assistant.ConversationPrompts
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.Exchange
import com.macedonga.visor.data.assistant.GeminiClient
import com.macedonga.visor.data.assistant.HandsetTools
import com.macedonga.visor.data.assistant.ModelConversation
import com.macedonga.visor.data.assistant.PhoneTools
import com.macedonga.visor.data.assistant.ProviderRouter
import com.macedonga.visor.data.assistant.Turn
import com.macedonga.visor.data.assistant.TurnTools
import com.macedonga.visor.data.assistant.WearerMemory
import com.macedonga.visor.data.assistant.asMessages
import com.macedonga.visor.data.assistant.mcp.DefaultMcpRepository
import com.macedonga.visor.data.assistant.mcp.DefaultMcpServerRepository
import com.macedonga.visor.data.assistant.mcp.Toolbox
import com.macedonga.visor.data.assistant.withoutDialect
import com.macedonga.visor.domain.model.assistant.ActionKind
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.testScopes
import java.nio.file.Files
import java.util.Locale
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The parts ModelConversation is made of, each on its own: memory, the tools of a turn, prompts and the providers' odds and ends. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ConversationPartsTest {
    private val diary = DefaultDiaryRepository(Files.createTempDirectory("diary").toFile(), testScopes())
    private val memory = WearerMemory(diary)
    private val phone = FakePhone()
    private val phoneTools = PhoneTools(phone)
    private val handsetTools = HandsetTools(phone) { null }
    private val hub = DefaultMcpRepository(context, DefaultMcpServerRepository(OwnDisk().stores), OkHttpClient(), testScopes())
    private val tools = TurnTools(memory, hub, phoneTools, handsetTools)
    private val none = Toolbox(emptyList(), "")

    private fun json(text: String) = VisorJson.parseToJsonElement(text) as JsonObject

    // --- What is remembered ----------------------------------------------------

    @Test fun `memory keeps and drops facts, and says what it knows`() {
        assertTrue(memory.prompt().endsWith(" You remember nothing about the wearer yet."))
        val remembered = ArrayList<String>()
        assertEquals(ToolResult("nothing to remember", true), memory.run("remember", json("""{"fact":"  "}"""), remembered))
        assertEquals(ToolResult("kept", false), memory.run("remember", json("""{"fact":" You like tea. "}"""), remembered))
        assertEquals(listOf("You like tea."), remembered)
        val kept = diary.memories.value.single()
        assertEquals("You like tea.", kept.text)
        assertTrue(memory.prompt().endsWith(" What you remember about the wearer, with each fact's id: [${kept.id}] You like tea."))
        assertEquals(ToolResult("no such fact", true), memory.run("forget", json("""{"id":"nope"}"""), remembered))
        assertEquals(ToolResult("forgotten", false), memory.run("forget", json("""{"id":"${kept.id}"}"""), remembered))
        assertTrue(diary.memories.value.isEmpty())
        assertNull("not a memory tool", memory.run("directions", json("{}"), remembered))
        assertEquals(listOf("remember", "forget"), memory.tools.map { it.name })
    }

    // --- The tools of a turn ---------------------------------------------------

    private fun app(name: String, ok: Boolean = true) =
        AppTool(name, "App", "Help.", json("""{"type":"object"}""")) { ToolResult("ran $it", !ok) }

    @Test fun `a turn's tools come in order, and an app's tool named like another gets a mark`() {
        val turn = Turn(none, canEnd = true, capturePhoto = { null }, cameraAction = { true }, apps = listOf(app("remember"), app("remember"), app("lights")))
        val names = tools.specs(AssistantConfig(vision = true), turn).map { it.name }
        val camera = CameraAction.entries.map { it.tool }
        assertEquals(listOf("remember", "forget", "end_conversation", "look_at_view") + camera, names.take(4 + camera.size))
        assertEquals(phoneTools.tools.map { it.name } + handsetTools.tools.map { it.name }, names.drop(4 + camera.size).dropLast(3))
        assertEquals(listOf("remember_", "remember__", "lights"), names.takeLast(3))
        assertEquals(setOf("remember_", "remember__", "lights"), turn.appNames.keys)
        assertEquals("with the camera off, only a stop", listOf(CameraAction.STOP_RECORDING), tools.cameraTools(AssistantConfig(vision = false)))
        assertEquals(listOf("remember", "forget"), tools.specs(AssistantConfig(), Turn(none)).map { it.name }.take(2))
        assertFalse(tools.specs(AssistantConfig(), Turn(none)).any { it.name == "end_conversation" || it.name == "look_at_view" })
    }

    @Test fun `a turn's tools run once each for the camera, and say what they did`() = runBlocking {
        var shot = 0
        val turn = Turn(none, canEnd = true, capturePhoto = { shot++; byteArrayOf(1) }, cameraAction = { false }, apps = listOf(app("lights", ok = false)))
        tools.specs(AssistantConfig(), turn)
        assertEquals(ToolResult("the glasses photo is attached", false), tools.run("look_at_view", JsonObject(emptyMap()), turn))
        assertEquals(
            ToolResult("a camera request was already made for this question; use that result", true),
            tools.run(CameraAction.TAKE_PHOTO.tool, JsonObject(emptyMap()), turn),
        )
        assertEquals(1, shot)
        assertEquals(1, turn.photo?.size)
        assertEquals(ToolResult("the glasses stop listening after your answer", false), tools.run("end_conversation", JsonObject(emptyMap()), turn))
        assertTrue(turn.ends)
        assertEquals(ToolResult("kept", false), tools.run("remember", json("""{"fact":"x"}"""), turn))
        assertEquals(listOf("x"), turn.remembered)
        assertEquals(ToolResult("ran {\"n\":1}", true), tools.run("lights", json("""{"n":1.0}"""), turn))
        assertEquals(ToolResult("unknown tool", true), tools.run("nothing", JsonObject(emptyMap()), turn))
        assertTrue(turn.toolsRan)
        assertEquals(
            listOf(ToolAction("Glasses", CameraAction.TAKE_PHOTO.title, false, kind = ActionKind.Camera(CameraAction.TAKE_PHOTO)), ToolAction("App", "lights", false)),
            turn.actions,
        )
        // Without canEnd, ending is no tool of the turn's.
        assertEquals(ToolResult("unknown tool", true), tools.run("end_conversation", JsonObject(emptyMap()), Turn(none)))
    }

    // --- Prompts ---------------------------------------------------------------

    @Test fun `the prompts' parts`() {
        val prompts = ConversationPrompts(memory, phoneTools, handsetTools)
        assertEquals("", prompts.tail(" ", ""))
        assertEquals(" A note. Be short.", prompts.tail("A note.", "Be short."))
        assertTrue(prompts.audio(null).contains("the wake phrase \"Hey Meta\";"))
        assertTrue(prompts.audio("Jarvis").contains("the wake phrase \"Hey Meta\" or \"Jarvis\";"))
        val phone = prompts.answer(Audience.PHONE, Locale.ITALY, canEnd = false, box = none, withPhoto = true)
        assertTrue(phone.startsWith("You are the assistant of a person who wears Meta smart glasses"))
        assertFalse(phone.contains("The glasses are set to"))
        val glasses = prompts.answer(Audience.GLASSES, Locale.ITALY, canEnd = true, box = none, withPhoto = true)
        assertTrue(glasses.contains(" The glasses are set to Italian."))
        assertTrue(glasses.endsWith("call end_conversation and answer in a few words."))
        assertTrue(prompts.live(Locale.ITALY, none, true, "A note.", "").endsWith(handsetTools.prompt + " A note."))
    }

    // --- The providers' odds and ends -------------------------------------------

    @Test fun `Gemini reads a schema in its own subset`() {
        val schema = json(
            """{"${'$'}schema":"x","type":"object","properties":{"a":{"type":["integer","null"],"const":1,"title":"A"},
                "b":{"type":"array","items":{"enum":[1,"two"]}},"c":"bad"},"required":["a","z"],"additionalProperties":false}"""
        )
        assertEquals(
            json("""{"type":"object","properties":{"a":{"type":"integer","nullable":true,"enum":["1"]},"b":{"type":"array","items":{"enum":["1","two"]}}},"required":["a"]}"""),
            GeminiClient.geminiSchema(schema),
        )
        assertNull("no inputs, no parameters", GeminiClient.geminiSchema(json("""{"type":"object"}""")))
        assertEquals(json("""{"type":"object"}"""), json("""{"${'$'}schema":"x","type":"object"}""").withoutDialect())
    }

    @Test fun `the conversation as messages, and searched words as spoken ones`() {
        val past = listOf(Exchange("", "On.", listOf(ToolAction("", "Light", true))), Exchange("Why?", "Because."))
        assertEquals(
            listOf("user" to "(spoken question)", "assistant" to "On. [Visor: Phone · Light, done]", "user" to "Why?", "assistant" to "Because."),
            past.asMessages().map { (it as JsonObject).let { m -> (m["role"] as JsonPrimitive).content to (m["content"] as JsonPrimitive).content } },
        )
        assertEquals("It is 330 m tall, says the site.", ModelConversation.spoken("It is 330 m tall ([site](https://a.b/c)), says [the site](https://a.b) [1](https://x.y)."))
        assertEquals("openrouter:web_search", ProviderRouter.chatSearch(Provider.OPENROUTER))
        assertNull(ProviderRouter.chatSearch(Provider.CLAUDE))
    }

    @Test fun `camera commands said in so many words`() {
        assertEquals(CameraAction.TAKE_PHOTO, ModelConversation.cameraKeyword("Hey Meta, take a photo!", Locale.US))
        assertEquals(CameraAction.STOP_RECORDING, ModelConversation.cameraKeyword(" Dừng  quay. ", Locale.forLanguageTag("vi")))
        assertNull("only English and Vietnamese", ModelConversation.cameraKeyword("take a photo", Locale.ITALY))
        assertNull(ModelConversation.cameraKeyword("take a photo of the cat", Locale.US))
    }
}
