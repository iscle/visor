package com.macedonga.visor.json

import com.macedonga.visor.FakeHttp
import com.macedonga.visor.data.assistant.LiveModelSession
import com.macedonga.visor.data.assistant.LivePlayout
import com.macedonga.visor.data.assistant.LiveToolOutcome
import com.macedonga.visor.data.assistant.liveSocket
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.CameraAction
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.ToolResult
import com.macedonga.visor.json.BrainRig.Companion.JPEG
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Base64
import java.util.Collections
import java.util.Locale
import kotlin.concurrent.thread
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** Live AI over a WebSocket: what each provider is sent, and what is made of what it says. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveModelSessionTest {
    private val server = LocalServer { LocalServer.Reply(404) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val calls: MutableList<String> = Collections.synchronizedList(ArrayList())
    private val sink = Sink()
    private lateinit var session: LiveModelSession
    private lateinit var started: Deferred<Unit>
    @Volatile private var frame: ByteArray? = null

    // A tool waits on this, when set, as a slow one would.
    @Volatile private var hold: CompletableDeferred<Unit>? = null

    private class Sink : LivePlayout {
        val log: MutableList<String> = Collections.synchronizedList(ArrayList())
        override fun recordTurn(turnId: String, startedAt: Long, question: String, answer: String, photo: ByteArray?, remembered: List<String>, actions: List<ToolAction>) {
            log += "turn $question | $answer | ${photo?.size} | $remembered | ${actions.map { it.what }}"
        }
        override fun pushAudio(turnId: String, samples: ShortArray, rate: Int, question: String, answer: String) { log += "audio ${samples.toList()} $rate" }
        override fun finishAudio(turnId: String) { log += "finish" }
        override suspend fun awaitAudioIdle() = Unit
        override val isSpeaking = true
        override fun interrupt() { log += "interrupt" }
        override fun note(text: String) { log += "note $text" }
        fun has(line: String) = awaitTrue("\"$line\" in $log") { line in log }
    }

    @After fun end() {
        if (::session.isInitialized) session.close()
        scope.cancel()
        server.close()
    }

    private fun open(change: AssistantConfig.() -> AssistantConfig): LocalServer.Ws {
        val tools = Seams.liveTools(
            "Be \"brief\" / kind.",
            """[{"type":"function","name":"remember","description":"Keep.","parameters":{"type":"object","properties":{"fact":{"type":"string"}}}}]""",
            """[{"name":"remember","description":"Keep.","parameters":{"type":"object","properties":{"fact":{"type":"string"}}}}]""",
        ) { name, input, _ ->
            calls += "$name ${Golden.parse(input)}"
            try {
                hold?.await()
            } catch (e: CancellationException) {
                sink.log += "tool cancelled"
                throw e
            }
            LiveToolOutcome(ToolResult("kept / ok", name == "bad"), if (name == "look_at_view") JPEG else null, emptyList(), listOf(ToolAction("", name, true)))
        }
        session = LiveModelSession(
            scope, AssistantConfig(liveApiKey = "sk-live").change(), Locale.ITALY, tools, sink, { frame },
            onSessionFailed = { sink.log += "failed $it" }, wsUrlOverride = server.url.replace("http", "ws") + "/live",
            httpClient = FakeHttp.client.liveSocket(),
        )
        started = scope.async { session.start() }
        return server.socket()
    }

    /** Why the session did not start. */
    private fun refused() = runBlocking { runCatching { started.soon() }.exceptionOrNull()?.message }
    private fun ready() = runBlocking { started.soon() }

    private fun LocalServer.Ws.sent(golden: String, vararg unfold: String) = Golden.check("live/$golden", next()) { Golden.unfold(it, *unfold) }

    // --- Gemini --------------------------------------------------------------

    private fun gemini(change: AssistantConfig.() -> AssistantConfig = { this }) = open { copy(liveProvider = Provider.GEMINI).change() }
    private val complete = """{"setupComplete":{}}"""

    @Test fun `gemini - the setup, and all it can say`() {
        val ws = gemini { copy(webSearch = true, liveVoice = "Kore", liveModel = "models/gemini-3.8-live-extended-thinking") }
        assertEquals("sk-live", ws.request.header("x-goog-api-key"))
        ws.sent("gemini-setup")
        ws.say(complete, binary = true)
        ready()
        session.hearPcm16k(ShortArray(640) { 1 })
        Golden.check("live/gemini-audio", ws.next()) { Golden.hide(it, "data", Regex("[A-Za-z0-9+/=]{1700,}")) }
        ws.say("""{"serverContent":{"inputTranscription":{"text":"Ciao \u00e8"},"outputTranscription":null}}""")
        ws.say("""{"serverContent":{"outputTranscription":{"text":"Sì \/ no"},"modelTurn":{"parts":[{"text":"x"},{"inlineData":{"mimeType":"audio/pcm;rate=24000","data":"AQACAA=="}},{"inlineData":{"mimeType":"image/png","data":"AQAB"}}]}}}""")
        ws.say("""{"serverContent":{"turnComplete":true},"usageMetadata":{"n":1}}""")
        sink.has("finish")
        assertTrue("audio [1, 2] 24000" in sink.log)
        sink.has("turn Ciao è | Sì / no | null | [] | []")
        ws.say("""{"toolCall":{"functionCalls":[{"id":"f1","name":"remember","args":{"fact":"a/b"}},{"name":"bad"},{"id":null,"name":"remember","args":null}]}}""")
        ws.sent("gemini-tool-response")
        assertEquals(listOf("""remember {"fact":"a/b"}""", "bad {}", "remember {}"), calls)
        ws.say("""{"serverContent":{"interrupted":"true"}}""")
        sink.has("interrupt")
        ws.say("""{"error":{"code":3}}""")
        sink.has("note Live AI: Gemini error: {\"code\":3}")
    }

    @Test fun `gemini - the least setup, and frames from the camera`() {
        frame = JPEG
        val ws = gemini { copy(liveVoice = "") }
        ws.sent("gemini-setup-plain")
        ws.say(complete)
        ready()
        ws.sent("gemini-video")
    }

    @Test fun `gemini - a resumed session names its handle`() {
        val ws = gemini()
        ws.next()
        ws.say(complete)
        ready()
        ws.say("""{"sessionResumptionUpdate":{"newHandle":"h/1","resumable":true}}""")
        ws.say("""{"goAway":{"timeLeft":"5s"}}""")
        server.socket().sent("gemini-setup-resumed")
    }

    @Test fun `gemini - a refusal, and noise that is passed over`() {
        val ws = gemini()
        ws.next()
        for (noise in listOf("", "{", "[]", "null", "{}", """{"serverContent":null,"toolCall":[]}""")) ws.say(noise)
        ws.say("""{"error":{"message":"bad key"}}""")
        assertEquals("bad key", refused())
    }

    @Test fun `audio from several threads and the server's words at once each keep their order and never mix`() {
        val ws = gemini()
        ws.next()
        ws.say(complete)
        ready()
        // 640 samples a call: one 40 ms frame each, so each frame sent must be one call's, whole.
        val mics = (1..4).map { t -> thread { repeat(50) { i -> session.hearPcm16k(ShortArray(640) { (t * 1000 + i).toShort() }) } } }
        val server = thread { repeat(100) { ws.say("""{"serverContent":{"inputTranscription":{"text":"w$it "}}}""") } }
        (mics + server).forEach(Thread::join)
        val frames = List(200) { pcm(ws.next()) }
        assertTrue("one call's audio, whole", frames.all { it.size == 640 && it.distinct().size == 1 })
        val byThread = frames.map { it[0].toInt() }.groupBy { it / 1000 }
        assertEquals(setOf(1, 2, 3, 4), byThread.keys)
        for ((t, sent) in byThread) assertEquals("thread $t in order", List(50) { t * 1000 + it }, sent)
        ws.say("""{"serverContent":{"turnComplete":true}}""")
        sink.has("finish")
        sink.has("turn ${List(100) { "w$it" }.joinToString(" ")} |  | null | [] | []")
    }

    @Test fun `closing ends the owner, cancels a tool in flight, and takes nothing more`() {
        hold = CompletableDeferred()
        val ws = gptLive()
        ws.next()
        ws.say("""{"type":"session.started"}""")
        ready()
        ws.say("""{"type":"response.event","event":{"type":"response.done","response":{"output":[{"type":"function_call","call_id":"c1","name":"remember","arguments":"{}"}]}}}""")
        awaitTrue("the tool runs") { calls.isNotEmpty() }
        session.close()
        Golden.same("""{"type":"session.close"}""", generateSequence { ws.next() }.first { "close" in it })
        sink.has("tool cancelled")
        // The session's own jobs, the owner among them, all end.
        runBlocking { withTimeout(5_000) { scope.coroutineContext.job.children.toList().joinAll() } }
        assertTrue(scope.coroutineContext.job.children.none { it.isActive })
        session.hearPcm16k(ShortArray(1280) { 1 })
        session.close()
        assertEquals("closed once", 1, sink.log.count { it == "interrupt" })
        assertTrue("no tool result after the close", sink.log.none { it.startsWith("turn") })
    }

    /** The PCM in a Gemini audio message. */
    private fun pcm(message: String): List<Short> {
        val data = Golden.parse(message).jsonObject["realtimeInput"]!!.jsonObject["audio"]!!.jsonObject["data"]!!.jsonPrimitive.content
        val b = ByteBuffer.wrap(Base64.getDecoder().decode(data)).order(ByteOrder.LITTLE_ENDIAN)
        return List(b.remaining() / 2) { b.short }
    }

    // --- GPT-Live ------------------------------------------------------------

    private fun gptLive(change: AssistantConfig.() -> AssistantConfig = { this }) = open { copy(provider = Provider.OPENAI, apiKey = "sk-live", liveProvider = Provider.OPENAI).change() }

    @Test fun `gpt-live - the start, and all it can say`() {
        val ws = gptLive { copy(webSearch = true, model = "gpt-6") }
        assertEquals("Bearer sk-live", ws.request.header("authorization"))
        ws.sent("gptlive-start")
        ws.say("""{"type":"session.started"}""")
        ready()
        session.hearPcm16k(ShortArray(1280) { 1 })
        Golden.check("live/gptlive-audio", ws.next()) { Golden.hide(it, "audio", Regex("[A-Za-z0-9+/=]{1700,}")) }
        frame = JPEG
        ws.say("""{"type":"session.input_transcript.delta","delta":"What is"}""")
        ws.sent("gptlive-frame")
        ws.say("""{"type":"session.output_transcript.delta","delta":"A cat"}""")
        ws.say("""{"type":"session.output_audio.delta","audio":"AQACAA=="}""")
        ws.say("""{"type":"session.output_audio.delta","delta":"AwAEAA=="}""")
        sink.has("audio [3, 4] 24000")
        sink.has("turn What is | A cat | 6 | [] | []")
        ws.say("""{"type":"response.event","event":{"type":"response.output_item.done","item":{"type":"function_call","call_id":"c1","name":"remember","arguments":"{\"fact\":\"a\\/b\"}"}}}""")
        ws.say("""{"type":"response.event","event":{"type":"response.done","response":{"output":[{"type":"function_call","call_id":"c1","name":"remember","arguments":"{\"fact\":\"a/b\"}"},
            {"type":"function_call","id":"i2","name":"look_at_view","arguments":""},{"type":"message"}]}}}""")
        for (i in 1..4) ws.sent("gptlive-tool-$i")
        assertEquals(listOf("""remember {"fact":"a/b"}""", "look_at_view {}"), calls)
        ws.say("""{"type":"error","error":{"message":"slow down"}}""")
        sink.has("note Live AI: slow down")
        ws.say("""{"type":"error","code":"a/b"}""")
        sink.has("""note Live AI: {"type":"error","code":"a/b"}""")
        session.close()
        // Frames may still come first.
        Golden.same("""{"type":"session.close"}""", generateSequence { ws.next() }.first { "close" in it })
    }

    @Test fun `gpt-live - a refusal`() {
        val ws = gptLive { copy(liveVoice = " ", webSearch = false, model = "") }
        ws.next()
        ws.say("""{"type":"error","error":{"message":"no such model","type":null}}""")
        assertEquals("no such model", refused())
    }

    // --- Realtime ------------------------------------------------------------

    private val created = """{"type":"session.created","session":{}}"""
    private val updated = """{"type":"session.updated","session":{}}"""

    @Test fun `realtime - OpenAI's session, and all it can say`() {
        val ws = open { copy(liveProvider = Provider.OPENAI, liveModel = "gpt-realtime-2.1", liveVoice = "marin") }
        ws.say(created)
        ws.sent("realtime-openai")
        ws.say(updated)
        ready()
        session.hearPcm16k(ShortArray(1280) { 1 })
        Golden.check("live/realtime-audio", ws.next()) { Golden.hide(it, "audio", Regex("[A-Za-z0-9+/=]{1700,}")) }
        frame = JPEG
        ws.say("""{"type":"input_audio_buffer.speech_started"}""")
        Golden.same("""{"type":"response.cancel"}""", ws.next())
        ws.sent("realtime-frame")
        ws.say("""{"type":"conversation.item.input_audio_transcription.delta","item_id":"i1","delta":"What"}""")
        ws.say("""{"type":"conversation.item.input_audio_transcription.completed","item_id":"i1","transcript":" What is it? "}""")
        ws.say("""{"type":"response.output_audio_transcript.delta","delta":"A "}""")
        ws.say("""{"type":"response.audio_transcript.delta","delta":"cat."}""")
        ws.say("""{"type":"response.output_audio_transcript.done","transcript":"ignored, it came in parts"}""")
        ws.say("""{"type":"response.audio.delta","delta":"AQACAA=="}""")
        sink.has("audio [1, 2] 24000")
        sink.has("turn What is it? | A cat. | 6 | [] | []")
        ws.say("""{"type":"response.function_call_arguments.done","call_id":"c1","name":"remember","arguments":"{fact:\"loose\",}"}""")
        ws.say("""{"type":"response.output_item.done","item":{"type":"function_call","call_id":"c2","name":"remember","arguments":"not json"}}""")
        ws.say("""{"type":"response.done","response":{"output":[{"type":"function_call","id":"c3","name":"remember"}]}}""")
        for (i in 1..4) ws.sent("realtime-tool-$i")
        assertEquals(listOf("""remember {"fact":"loose"}""", "remember {}", "remember {}"), calls)
        ws.say("""{"type":"response.done","response":{"output":[]}}""")
        sink.has("finish")
        ws.say("""{"type":"error","error":{"message":"Cancellation failed: no active response"}}""")
        ws.say("""{"type":"error","error":{"message":"oops"}}""")
        sink.has("note Live AI: oops")
        assertTrue(sink.log.none { "ancellation" in it })
    }

    @Test fun `realtime - a compatible server of the older shape`() {
        val ws = open { copy(liveProvider = Provider.OPENAI_COMPATIBLE, liveModel = "omni", liveApiKey = "") }
        assertEquals(null, ws.request.header("authorization"))
        ws.say(created)
        ws.sent("realtime-compatible")
        ws.say("""{"type":"error","error":{"message":"Unknown_Parameter: session.type"}}""")
        ws.sent("realtime-legacy")
        ws.say(updated)
        ready()
    }

    @Test fun `realtime - Grok`() {
        val ws = open { copy(liveProvider = Provider.GROK, webSearch = true) }
        ws.say(created)
        ws.sent("realtime-grok")
        ws.say("""{"type":"error","error":"flat"}""")
        assertEquals("""{"type":"error","error":"flat"}""", refused())
    }

    // --- The tools it shares with text answers -------------------------------

    @Test fun `the tools and instructions of a session`() {
        FakeHttp.start { throw IOException("no network") }
        val nasty = Seams.appTool("nasty", "App", "Help.", """{"${'$'}schema":"x","type":"object","properties":{"a":{"type":["integer","null"],"const":1}},"required":["a"]}""") { ToolResult("got " + Golden.parse(it), false) }
        val rig = BrainRig(memories = """[{"id":"m00001","text":"You like tea.","at":1}]""", apps = listOf(nasty)) { copy(instructions = "Be kind.") }
        val set = runBlocking { rig.brain.liveTools(Locale.ITALY, "A note.", hasCamera = true, capturePhoto = { JPEG }, cameraAction = { _: CameraAction -> false }) }
        Golden.check("live/toolset", Golden.parse("""{"openai":${Seams.openAiTools(set)},"gemini":${Seams.geminiTools(set)}}"""))
        Golden.check("live/instructions", JsonPrimitive(set.instructions), normalise = Golden::clock)
        runBlocking {
            assertEquals("got {\"a\":1}", Seams.run(set, "visor__nasty", """{"a":1}""", null).result.text)
            assertEquals(listOf("x"), Seams.run(set, "visor.remember", """{"fact":" x "}""", null).remembered)
            assertEquals(6, Seams.run(set, "look_at_view", "{}", null).photo?.size)
        }
    }
}
