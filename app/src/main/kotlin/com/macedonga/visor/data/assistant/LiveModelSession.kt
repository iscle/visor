package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.api.AudioAppend
import com.macedonga.visor.data.assistant.api.AudioSetup
import com.macedonga.visor.data.assistant.api.AudioSide
import com.macedonga.visor.data.assistant.api.Empty
import com.macedonga.visor.data.assistant.api.FunctionOutput
import com.macedonga.visor.data.assistant.api.GeminiData
import com.macedonga.visor.data.assistant.api.GeminiLiveEvent
import com.macedonga.visor.data.assistant.api.GeminiLiveMessage
import com.macedonga.visor.data.assistant.api.GeminiPart
import com.macedonga.visor.data.assistant.api.GeminiResult
import com.macedonga.visor.data.assistant.api.GeminiThinking
import com.macedonga.visor.data.assistant.api.GeminiTool
import com.macedonga.visor.data.assistant.api.GeminiTurn
import com.macedonga.visor.data.assistant.api.GptLiveSession
import com.macedonga.visor.data.assistant.api.InputImage
import com.macedonga.visor.data.assistant.api.InputText
import com.macedonga.visor.data.assistant.api.ItemCreate
import com.macedonga.visor.data.assistant.api.MessageItem
import com.macedonga.visor.data.assistant.api.PcmFormat
import com.macedonga.visor.data.assistant.api.RealtimeEvent
import com.macedonga.visor.data.assistant.api.RealtimeSession
import com.macedonga.visor.data.assistant.api.ResponseItem
import com.macedonga.visor.data.assistant.api.SessionMessage
import com.macedonga.visor.data.assistant.api.Typed
import com.macedonga.visor.data.assistant.api.argumentsOf
import com.macedonga.visor.data.assistant.api.element
import com.macedonga.visor.data.assistant.api.liveError
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.isLiveModelId
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import java.net.URLEncoder
import java.util.Base64
import java.util.Collections
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString

/** Playout and diary sink for a [LiveModelSession]. */
internal interface LivePlayout {
    fun recordTurn(
        turnId: String,
        startedAt: Long,
        question: String,
        answer: String,
        photo: ByteArray?,
        remembered: List<String>,
        actions: List<ToolAction>,
    )

    fun pushAudio(turnId: String, samples: ShortArray, rate: Int, question: String, answer: String)

    fun finishAudio(turnId: String)

    suspend fun awaitAudioIdle()

    val isSpeaking: Boolean

    fun interrupt()

    fun note(text: String)
}

internal enum class LiveProtocol { GEMINI, OPENAI_GPT_LIVE, OPENAI_REALTIME }

internal fun liveProtocolFor(provider: Provider, model: String): LiveProtocol = when {
    provider == Provider.GEMINI -> LiveProtocol.GEMINI
    model.trim().lowercase().startsWith("gpt-live") -> LiveProtocol.OPENAI_GPT_LIVE
    else -> LiveProtocol.OPENAI_REALTIME
}

internal fun toWsBase(httpBase: String): String {
    val s = httpBase.trim().trimEnd('/')
    return when {
        s.startsWith("wss://", ignoreCase = true) || s.startsWith("ws://", ignoreCase = true) -> s
        s.startsWith("https://", ignoreCase = true) -> "wss://" + s.substring(8)
        s.startsWith("http://", ignoreCase = true) -> "ws://" + s.substring(7)
        else -> "wss://$s"
    }
}

/**
 * A bidirectional WebSocket audio-to-audio session for Live AI across Gemini Live (`BidiGenerateContent`),
 * OpenAI GPT-Live (`/v1/live/sessions`), and OpenAI / Grok / compatible Realtime (`/v1/realtime`).
 */
internal class LiveModelSession(
    parentScope: CoroutineScope,
    private val config: AssistantConfig,
    private val locale: Locale,
    private val toolset: LiveToolset,
    private val playout: LivePlayout,
    private val frameProvider: suspend () -> ByteArray?,
    private val onSessionFailed: (String) -> Unit = {},
    private val wsUrlOverride: String? = null,
    httpClient: OkHttpClient,
) {
    private val provider = checkNotNull(config.liveProvider) { "no live provider set" }
    private val model = config.effectiveLiveModel
    private val voice = config.effectiveLiveVoice
    private val key = config.effectiveLiveKey
    private val api = config.effectiveLiveApi
    private val protocol = liveProtocolFor(provider, model)
    private val vision = config.vision && provider != Provider.GROK
    private val webSearch =
        config.webSearch && (provider == Provider.GEMINI || provider == Provider.OPENAI || provider == Provider.GROK)

    private val scope =
        CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + parentScope.coroutineContext)
    private val client = httpClient
    private val inputRate = if (protocol == LiveProtocol.GEMINI) 16_000 else 24_000
    private val micResampler = PcmResampler(16_000, inputRate)

    // Coalesce microphone audio to ~40 ms frames and hold early speech while the handshake finishes.
    private val micLock = Any()
    private val minSendBytes = inputRate / 25 * 2
    private var micStaging = ByteArray(0)
    private val earlyAudio = ArrayDeque<ByteArray>()
    private var earlyBytes = 0

    @Volatile
    private var ws: WebSocket? = null

    // Completed on OkHttp's thread, replaced on a resume: swapped with [ready] under [micLock].
    @Volatile
    private var readyDeferred = CompletableDeferred<Unit>()

    @Volatile
    private var ready = false
    private val closed = AtomicBoolean(false)
    private var videoJob: Job? = null
    private var idleTurnJob: Job? = null

    @Volatile
    private var lastAudioDeltaMs = 0L
    private val activeToolCalls = AtomicInteger(0)

    @Volatile
    private var resumptionHandle: String? = null

    @Volatile
    private var latestFrame: ByteArray? = null
    private var legacyRealtimeRetried = false
    private var carryByte = -1

    @Volatile
    private var lastVisionSentMs = 0L

    private class TurnState(
        val id: String = UUID.randomUUID().toString(),
        val startedAt: Long = System.currentTimeMillis(),
        var photo: ByteArray? = null,
    ) {
        val question = StringBuilder()
        val answer = StringBuilder()
        val remembered = ArrayList<String>()
        val actions = ArrayList<ToolAction>()
        var lastItemId = ""
        var itemStart = 0
        var audioSent = false
        var done = false
    }

    private data class CallSpec(val id: String, val name: String, val arguments: String)

    private val stateLock = Any()
    private var currentTurn: TurnState? = null
    private val pendingCalls = LinkedHashMap<String, CallSpec>()
    private val handledCallIds: MutableSet<String> =
        Collections.newSetFromMap(ConcurrentHashMap())

    /** Opens the WebSocket and waits for the session handshake (`setupComplete`, `session.started`, or `session.updated`). */
    suspend fun start() {
        connect(resuming = false)
        // A plain error, not a cancellation: the caller falls back to speech recognition on it.
        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { readyDeferred.await() }
            ?: throw IllegalStateException("no handshake in ${HANDSHAKE_TIMEOUT_MS / 1000} s")
        if (vision) {
            videoJob = scope.launch { refreshFrames() }
        }
    }

    /** 16 kHz mono PCM from the glasses' s0 Opus microphone stream. */
    fun hearPcm16k(samples: ShortArray) {
        if (closed.get() || samples.isEmpty()) return
        val bytes = synchronized(micLock) {
            val resampled = micResampler.push(samples)
            if (resampled.isEmpty()) return
            micStaging += pcmToBytes(resampled)
            if (micStaging.size < minSendBytes) return
            val chunk = micStaging
            micStaging = ByteArray(0)
            if (!ready) {
                while (earlyBytes + chunk.size > MAX_EARLY_BYTES && earlyAudio.isNotEmpty()) {
                    earlyBytes -= earlyAudio.removeFirst().size
                }
                earlyAudio.addLast(chunk)
                earlyBytes += chunk.size
                return
            }
            chunk
        }
        sendAudioChunk(bytes)
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        ready = false
        videoJob?.cancel()
        idleTurnJob?.cancel()
        val socket = ws
        ws = null
        if (socket != null) {
            if (protocol == LiveProtocol.OPENAI_GPT_LIVE) {
                runCatching { socket.send(VisorJson.encodeToString(Typed("session.close"))) }
            }
            runCatching { socket.close(1000, null) }
        }
        playout.interrupt()
        scope.cancel()
    }

    private fun connect(resuming: Boolean) {
        if (closed.get()) return
        if (resuming) synchronized(micLock) {
            ready = false
            readyDeferred = CompletableDeferred()
        }
        val url = wsUrlOverride ?: when (protocol) {
            LiveProtocol.GEMINI -> GEMINI_WS_URL
            LiveProtocol.OPENAI_GPT_LIVE -> "${toWsBase(api)}/live/sessions"
            LiveProtocol.OPENAI_REALTIME -> "${toWsBase(api)}/realtime?model=" + URLEncoder.encode(
                model,
                "UTF-8"
            )
        }
        val req = Request.Builder().url(url).apply {
            when (protocol) {
                LiveProtocol.GEMINI -> if (key.isNotBlank()) header("x-goog-api-key", key)
                LiveProtocol.OPENAI_GPT_LIVE, LiveProtocol.OPENAI_REALTIME -> if (key.isNotBlank()) header(
                    "Authorization",
                    "Bearer $key"
                )
            }
        }.build()
        playout.note("Live AI: connecting to ${provider.title.ifEmpty { "server" }} ($model)")
        ws = client.newWebSocket(req, Listener())
    }

    private inner class Listener : WebSocketListener() {
        private var updateSent = false

        override fun onOpen(webSocket: WebSocket, response: Response) {
            if (closed.get()) return
            when (protocol) {
                LiveProtocol.GEMINI -> sendGeminiSetup(webSocket)
                LiveProtocol.OPENAI_GPT_LIVE -> sendGptLiveStart(webSocket)
                LiveProtocol.OPENAI_REALTIME -> {
                    // OpenAI and Grok send session.created first; if a compatible server stays quiet, send session.update anyway.
                    scope.launch {
                        delay(700)
                        if (!closed.get() && ws === webSocket && !updateSent) {
                            updateSent = true
                            sendRealtimeUpdate(webSocket, legacy = false)
                        }
                    }
                }
            }
        }

        override fun onMessage(webSocket: WebSocket, text: String) =
            handleMessage(webSocket, text) { updateSent = true }

        // Gemini BidiGenerateContent delivers UTF-8 JSON inside binary WebSocket frames.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) =
            handleMessage(webSocket, bytes.utf8()) { updateSent = true }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(code, null) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (closed.get() || ws !== webSocket) return
            val detail = reason.ifBlank { "code $code" }
            if (!readyDeferred.isCompleted) {
                readyDeferred.completeExceptionally(IllegalStateException("connection closed ($detail)"))
                return
            }
            if (protocol == LiveProtocol.GEMINI && resumptionHandle != null) {
                playout.note("Live AI: reconnecting Gemini session ($detail)")
                connect(resuming = true)
            } else {
                playout.note("Live AI: live connection closed ($detail)")
                onSessionFailed(detail)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (closed.get() || ws !== webSocket) return
            val detail =
                response?.let { "HTTP ${it.code}" } ?: (t.message ?: t.javaClass.simpleName)
            if (!readyDeferred.isCompleted) {
                readyDeferred.completeExceptionally(IllegalStateException(detail, t))
                return
            }
            playout.note("Live AI: live connection failed ($detail)")
            onSessionFailed(detail)
        }
    }

    private fun markReady() {
        if (closed.get()) return
        val pending = synchronized(micLock) {
            ready = true
            val copy = earlyAudio.toList()
            earlyAudio.clear()
            earlyBytes = 0
            copy
        }
        readyDeferred.complete(Unit)
        playout.note("Live AI: $model is listening")
        for (chunk in pending) sendAudioChunk(chunk)
    }

    private fun sendAudioChunk(pcmBytes: ByteArray) {
        val socket = ws ?: return
        if (!ready || closed.get() || pcmBytes.isEmpty()) return
        val b64 = Base64.getEncoder().encodeToString(pcmBytes)
        val msg = when (protocol) {
            LiveProtocol.GEMINI ->
                VisorJson.encodeToString(
                    GeminiLiveMessage(
                        realtimeInput = GeminiLiveMessage.Input(
                            audio = GeminiData("audio/pcm;rate=16000", b64)
                        )
                    )
                )

            LiveProtocol.OPENAI_GPT_LIVE -> VisorJson.encodeToString(
                AudioAppend(
                    "session.input_audio.append",
                    b64
                )
            )

            LiveProtocol.OPENAI_REALTIME -> VisorJson.encodeToString(
                AudioAppend(
                    "input_audio_buffer.append",
                    b64
                )
            )
        }
        socket.send(msg)
    }

    private suspend fun refreshFrames() {
        while (scope.isActive && !closed.get()) {
            val jpeg = runSuspendCatching { frameProvider() }.getOrNull()
            if (jpeg != null) {
                latestFrame = jpeg
                val socket = ws
                if (protocol == LiveProtocol.GEMINI && ready && socket != null) {
                    val b64 = Base64.getEncoder().encodeToString(jpeg)
                    val input = GeminiLiveMessage.Input(video = GeminiData("image/jpeg", b64))
                    socket.send(VisorJson.encodeToString(GeminiLiveMessage(realtimeInput = input)))
                }
            }
            delay(GEMINI_VIDEO_INTERVAL_MS)
        }
    }

    // --- Handshakes ----------------------------------------------------------

    private fun sendGeminiSetup(socket: WebSocket) {
        val modelId = "models/" + model.removePrefix("models/")
        val tools = listOfNotNull(
            if (webSearch) GeminiTool(googleSearch = Empty()) else null,
            toolset.geminiFunctions.ifEmpty { null }?.let { GeminiTool(functionDeclarations = it) },
        )
        val setup = GeminiLiveMessage.Setup(
            model = modelId,
            generationConfig = GeminiLiveMessage.Config(
                speechConfig = voice.ifBlank { null }?.let { GeminiLiveMessage.Speech(it) },
                // Only thinking variants accept thinkingConfig; plain gemini-3.8-live rejects it.
                thinkingConfig = if ("thinking" in modelId.lowercase()) GeminiThinking("low") else null,
            ),
            systemInstruction = GeminiTurn(listOf(GeminiPart(text = toolset.instructions))),
            sessionResumption = GeminiLiveMessage.Resumption(resumptionHandle),
            tools = tools.ifEmpty { null },
        )
        socket.send(VisorJson.encodeToString(GeminiLiveMessage(setup = setup)))
    }

    private fun sendGptLiveStart(socket: WebSocket) {
        val voicePrompt =
            "You are the voice of Visor in a pair of Meta smart glasses. Speak naturally and concisely in " +
                    "${locale.getDisplayLanguage(Locale.ENGLISH)}, matching the language the wearer speaks. No lists, markdown, emoji or URLs. " +
                    "Rely on your responses backend whenever tools, memories, web search or the camera view are needed."
        val audio = AudioSetup(
            format = PcmFormat(),
            output = voice.ifBlank { null }?.let { AudioSide(voice = it) })
        val delegationModel = config.model.takeIf {
            config.provider == Provider.OPENAI && it.isNotBlank() && !isLiveModelId(it)
        }
            ?: DEFAULT_GPT_LIVE_BACKEND
        val tools = serverTools() + toolset.functions.map { element(it) }
        val backend = GptLiveSession.Backend(
            delegationModel,
            toolset.instructions,
            tools.ifEmpty { null },
            if (tools.isEmpty()) null else "auto",
        )
        val session = GptLiveSession(model, voicePrompt, audio, GptLiveSession.Delegation(backend))
        socket.send(VisorJson.encodeToString(SessionMessage("session.start", session)))
    }

    /** The search the service runs itself, when it is on. */
    private fun serverTools(): List<JsonElement> =
        if (webSearch) listOf(element(Typed("web_search"))) else emptyList()

    private fun sendRealtimeUpdate(socket: WebSocket, legacy: Boolean) {
        val functions = toolset.functions.map { element(it) }.ifEmpty { null }
        val toolChoice = if (functions == null) null else "auto"
        val session = when {
            provider == Provider.GROK -> RealtimeSession(
                instructions = toolset.instructions,
                turnDetection = Typed("server_vad"),
                audio = AudioSetup(input = AudioSide(PcmFormat()), output = AudioSide(PcmFormat())),
                voice = voice.ifBlank { null },
                tools = (serverTools() + functions.orEmpty()).ifEmpty { null },
            )

            legacy -> RealtimeSession(
                instructions = toolset.instructions,
                modalities = listOf("text", "audio"),
                inputAudioFormat = "pcm16",
                outputAudioFormat = "pcm16",
                turnDetection = Typed("server_vad"),
                voice = voice.ifBlank { null },
                tools = functions,
                toolChoice = toolChoice,
            )

            else -> RealtimeSession(
                instructions = toolset.instructions,
                type = "realtime",
                outputModalities = listOf("audio"),
                audio = AudioSetup(
                    input = AudioSide(
                        PcmFormat(),
                        turnDetection = Typed("semantic_vad"),
                        transcription = if (provider == Provider.OPENAI) AudioSide.Transcription("gpt-4o-mini-transcribe") else null,
                    ),
                    output = AudioSide(PcmFormat(), voice.ifBlank { null }),
                ),
                tools = functions,
                toolChoice = toolChoice,
            )
        }
        socket.send(VisorJson.encodeToString(SessionMessage("session.update", session)))
    }

    // --- Incoming events -----------------------------------------------------

    private fun handleMessage(socket: WebSocket, raw: String, markUpdateSent: () -> Unit) {
        if (closed.get() || raw.isBlank()) return
        when (protocol) {
            LiveProtocol.GEMINI -> handleGemini(
                socket,
                runCatching { VisorJson.decodeFromString<GeminiLiveEvent>(raw) }.getOrNull()
                    ?: return
            )

            else -> {
                val event =
                    runCatching { VisorJson.decodeFromString<RealtimeEvent>(raw) }.getOrNull()
                        ?: return
                if (protocol == LiveProtocol.OPENAI_GPT_LIVE) handleGptLive(
                    socket,
                    event,
                    raw
                ) else handleRealtime(socket, event, raw, markUpdateSent)
            }
        }
    }

    private fun handleGemini(socket: WebSocket, event: GeminiLiveEvent) {
        if (event.setupComplete != null) {
            markReady()
            return
        }
        if (event.error is JsonObject) {
            val msg = liveError(event.error, event.error.toString())
            if (!readyDeferred.isCompleted) readyDeferred.completeExceptionally(
                IllegalStateException(msg)
            )
            else playout.note("Live AI: Gemini error: $msg")
            return
        }
        event.sessionResumptionUpdate?.newHandle?.takeIf { it.isNotEmpty() }
            ?.let { resumptionHandle = it }
        if (event.goAway != null && resumptionHandle != null) {
            playout.note("Live AI: server requested reconnect; resuming session")
            runCatching { socket.close(1000, null) }
            connect(resuming = true)
            return
        }
        event.serverContent?.let { sc ->
            if (sc.interrupted) {
                interruptTurn()
            }
            sc.inputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { delta ->
                appendUserTranscript(delta, replace = false)
            }
            sc.outputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { delta ->
                appendAssistantTranscript(delta, replace = false)
            }
            for (inline in sc.modelTurn?.parts.orEmpty().mapNotNull { it.inlineData }) {
                if (inline.mimeType.startsWith("audio/pcm") && inline.data.isNotEmpty()) emitPcmBytes(
                    Base64.getDecoder().decode(inline.data),
                    24_000
                )
            }
            if (sc.turnComplete) {
                finishModelTurn()
            }
        }
        event.toolCall?.functionCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
            activeToolCalls.incrementAndGet()
            scope.launch {
                try {
                    val results = calls.map {
                        GeminiResult(
                            it,
                            runToolAndRecord(it.name, it.arguments).result
                        )
                    }
                    ws?.send(
                        VisorJson.encodeToString(
                            GeminiLiveMessage(
                                toolResponse = GeminiLiveMessage.ToolResponse(
                                    results
                                )
                            )
                        )
                    )
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    playout.note("Live AI: tool execution failed: ${e.message}")
                } finally {
                    activeToolCalls.decrementAndGet()
                }
            }
        }
    }

    private fun handleGptLive(socket: WebSocket, event: RealtimeEvent, raw: String) {
        when (event.type) {
            "session.started" -> markReady()
            "session.input_transcript.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) {
                    val wasNew = isFreshUserTurn()
                    if (wasNew && playout.isSpeaking) interruptTurn()
                    appendUserTranscript(delta, replace = false)
                    if (wasNew && vision) sendVisionFrame(socket, "response.item.create")
                }
            }

            "session.output_transcript.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) appendAssistantTranscript(delta, replace = false)
            }

            "session.output_audio.delta" -> {
                val b64 = event.audio.ifEmpty { event.delta }
                if (b64.isNotEmpty()) {
                    emitPcmBytes(Base64.getDecoder().decode(b64), 24_000)
                    scheduleGptLiveTurnEnd()
                }
            }

            "response.event" -> {
                val inner = event.event ?: return
                when (inner.type) {
                    "response.output_item.done" -> inner.item?.let(::collectFunctionCall)
                    "response.done" -> {
                        inner.response?.output?.forEach(::collectFunctionCall)
                        val calls = drainPendingCalls()
                        if (calls.isNotEmpty()) {
                            runOpenAiToolCalls(
                                socket,
                                calls,
                                itemCreateType = "response.item.create"
                            )
                        }
                    }
                }
            }

            "error" -> {
                val msg = liveError(event.error, raw)
                if (!readyDeferred.isCompleted) readyDeferred.completeExceptionally(
                    IllegalStateException(msg)
                )
                else playout.note("Live AI: $msg")
            }
        }
    }

    private fun handleRealtime(
        socket: WebSocket,
        event: RealtimeEvent,
        raw: String,
        markUpdateSent: () -> Unit
    ) {
        when (event.type) {
            "session.created" -> {
                markUpdateSent()
                sendRealtimeUpdate(socket, legacy = false)
                // Minimal compatible servers may not emit session.updated; mark ready shortly if no error came.
                scope.launch {
                    delay(1_200)
                    if (!closed.get() && ws === socket && !readyDeferred.isCompleted) markReady()
                }
            }

            "session.updated" -> markReady()
            "input_audio_buffer.speech_started" -> {
                val wasSpeaking = playout.isSpeaking
                interruptTurn()
                if (wasSpeaking) socket.send(VisorJson.encodeToString(Typed("response.cancel")))
                startNewUserTurn()
                if (vision) sendVisionFrame(socket, "conversation.item.create")
            }

            "conversation.item.input_audio_transcription.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) appendUserTranscript(
                    delta,
                    replace = false,
                    itemId = event.itemId
                )
            }

            "conversation.item.input_audio_transcription.completed" -> {
                val text = event.transcript.trim()
                if (text.isNotEmpty()) appendUserTranscript(
                    text,
                    replace = true,
                    itemId = event.itemId
                )
            }

            "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) appendAssistantTranscript(delta, replace = false)
            }

            "response.output_audio_transcript.done", "response.audio_transcript.done" -> {
                val text = event.transcript.trim()
                if (text.isNotEmpty()) appendAssistantTranscript(text, replace = true)
            }

            "response.output_audio.delta", "response.audio.delta" -> {
                val b64 = event.delta
                if (b64.isNotEmpty()) emitPcmBytes(Base64.getDecoder().decode(b64), 24_000)
            }

            "response.output_audio.done", "response.audio.done" -> {
                synchronized(stateLock) { currentTurn?.id }?.let(playout::finishAudio)
            }

            "response.output_item.done" -> event.item?.let(::collectFunctionCall)
            "response.function_call_arguments.done" -> {
                val callId = event.callId
                val name = event.name
                if (callId.isNotEmpty() && name.isNotEmpty()) {
                    synchronized(stateLock) {
                        if (callId !in handledCallIds) pendingCalls[callId] =
                            CallSpec(callId, name, event.arguments)
                    }
                }
            }

            "response.done" -> {
                event.response?.output?.forEach(::collectFunctionCall)
                val calls = drainPendingCalls()
                if (calls.isNotEmpty()) {
                    runOpenAiToolCalls(socket, calls, itemCreateType = "conversation.item.create")
                } else {
                    finishModelTurn()
                }
            }

            "error" -> {
                val msg = liveError(event.error, raw)
                if (!ready && !legacyRealtimeRetried && provider != Provider.GROK &&
                    ("session.type" in msg || "output_modalities" in msg || "unknown_parameter" in msg.lowercase())
                ) {
                    legacyRealtimeRetried = true
                    sendRealtimeUpdate(socket, legacy = true)
                    return
                }
                if (!readyDeferred.isCompleted) readyDeferred.completeExceptionally(
                    IllegalStateException(msg)
                )
                else if ("cancellation failed" !in msg.lowercase() && "no active response" !in msg.lowercase()) {
                    playout.note("Live AI: $msg")
                }
            }
        }
    }

    // --- Turn, vision & tool helpers -----------------------------------------

    private fun collectFunctionCall(item: ResponseItem) {
        if (item.type != "function_call") return
        val callId = item.callId.ifEmpty { item.id }
        if (callId.isEmpty() || item.name.isEmpty()) return
        synchronized(stateLock) {
            if (callId !in handledCallIds) {
                pendingCalls[callId] = CallSpec(callId, item.name, item.arguments)
            }
        }
    }

    private fun drainPendingCalls(): List<CallSpec> = synchronized(stateLock) {
        if (pendingCalls.isEmpty()) return emptyList()
        val list = pendingCalls.values.toList()
        pendingCalls.clear()
        list.forEach { handledCallIds += it.id }
        list
    }

    private fun runOpenAiToolCalls(
        socket: WebSocket,
        calls: List<CallSpec>,
        itemCreateType: String
    ) {
        activeToolCalls.incrementAndGet()
        scope.launch {
            try {
                var attachedPhoto: ByteArray? = null
                for (call in calls) {
                    val outcome = runToolAndRecord(call.name, argumentsOf(call.arguments))
                    socket.send(
                        VisorJson.encodeToString(
                            ItemCreate(
                                itemCreateType,
                                element(FunctionOutput(call.id, outcome.result.text))
                            )
                        )
                    )
                    if (outcome.photo != null) attachedPhoto = outcome.photo
                }
                if (attachedPhoto != null && vision) {
                    sendImageItem(socket, itemCreateType, attachedPhoto)
                }
                playout.awaitAudioIdle()
                socket.send(VisorJson.encodeToString(Typed("response.create")))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                playout.note("Live AI: tool execution failed: ${e.message}")
            } finally {
                activeToolCalls.decrementAndGet()
            }
        }
    }

    private suspend fun runToolAndRecord(name: String, args: JsonObject): LiveToolOutcome {
        val latest =
            if (vision) runSuspendCatching { frameProvider() }.getOrNull()?.also { latestFrame = it }
                ?: latestFrame else null
        val outcome = toolset.call(name, args, latest)
        synchronized(stateLock) {
            val turn = ensureTurnLocked()
            if (outcome.photo != null) turn.photo = outcome.photo
            turn.remembered += outcome.remembered
            turn.actions += outcome.actions
            syncTurnLocked(turn)
        }
        return outcome
    }

    private fun sendVisionFrame(socket: WebSocket, itemCreateType: String) {
        val now = System.currentTimeMillis()
        if (now - lastVisionSentMs < MIN_VISION_GAP_MS) return
        lastVisionSentMs = now
        scope.launch {
            val jpeg = runSuspendCatching { frameProvider() }.getOrNull()?.also { latestFrame = it }
                ?: latestFrame ?: return@launch
            synchronized(stateLock) {
                val turn = ensureTurnLocked()
                if (turn.photo == null) turn.photo = jpeg
                syncTurnLocked(turn)
            }
            sendImageItem(socket, itemCreateType, jpeg)
        }
    }

    private fun sendImageItem(socket: WebSocket, itemCreateType: String, jpeg: ByteArray) {
        val dataUrl = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
        val item = MessageItem(
            listOf(
                element(InputText("Current view from the wearer's glasses.")),
                element(InputImage(dataUrl))
            )
        )
        socket.send(VisorJson.encodeToString(ItemCreate(itemCreateType, element(item))))
    }

    private fun scheduleGptLiveTurnEnd() {
        lastAudioDeltaMs = System.nanoTime() / 1_000_000
        // Checked and set together: two deltas at once start one wait, not two.
        synchronized(stateLock) {
            if (idleTurnJob?.isActive == true) return
            idleTurnJob = scope.launch {
                while (isActive && !closed.get()) {
                    delay(150)
                    val idleMs = System.nanoTime() / 1_000_000 - lastAudioDeltaMs
                    if (idleMs >= GPT_LIVE_AUDIO_IDLE_MS && activeToolCalls.get() == 0) {
                        finishModelTurn()
                        return@launch
                    }
                }
            }
        }
    }

    private fun isFreshUserTurn(): Boolean = synchronized(stateLock) {
        val t = currentTurn
        t == null || t.done || t.audioSent
    }

    private fun startNewUserTurn() = synchronized(stateLock) {
        carryByte = -1
        val cur = currentTurn
        if (cur == null || cur.done || cur.audioSent || cur.answer.isNotEmpty() || cur.actions.isNotEmpty()) {
            currentTurn = TurnState(photo = if (vision) latestFrame else null)
        }
    }

    private fun appendUserTranscript(text: String, replace: Boolean, itemId: String = "") =
        synchronized(stateLock) {
            val cur = currentTurn
            val turn = when {
                cur == null -> TurnState(photo = if (vision) latestFrame else null).also {
                    currentTurn = it
                }
                // An async completed transcript arriving right after a fast answer fills that turn's question.
                replace && cur.question.isEmpty() -> cur
                cur.done -> TurnState(photo = if (vision) latestFrame else null).also {
                    currentTurn = it
                }

                else -> cur
            }
            if (itemId.isNotEmpty() && itemId != turn.lastItemId) {
                if (turn.question.isNotEmpty() && !turn.question.endsWith(' ')) turn.question.append(
                    ' '
                )
                turn.lastItemId = itemId
                turn.itemStart = turn.question.length
            }
            if (replace) {
                turn.question.setLength(turn.itemStart)
                turn.question.append(text)
            } else {
                turn.question.append(text)
            }
            syncTurnLocked(turn)
        }

    private fun appendAssistantTranscript(text: String, replace: Boolean) =
        synchronized(stateLock) {
            val cur = currentTurn
            val turn = if (cur == null || cur.done) {
                TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
            } else cur
            if (replace) {
                if (turn.answer.isEmpty()) turn.answer.append(text)
            } else {
                turn.answer.append(text)
            }
            syncTurnLocked(turn)
        }

    private fun emitPcmBytes(raw: ByteArray, rate: Int) {
        if (raw.isEmpty() || closed.get()) return
        val samples: ShortArray
        val turnId: String
        val q: String
        val a: String
        synchronized(stateLock) {
            val combined = if (carryByte >= 0) {
                ByteArray(raw.size + 1).also {
                    it[0] = carryByte.toByte()
                    System.arraycopy(raw, 0, it, 1, raw.size)
                }
            } else raw
            val even = combined.size and 1.inv()
            carryByte = if (combined.size > even) combined[even].toInt() and 0xFF else -1
            if (even == 0) return
            samples = bytesToPcm(combined, even)
            val turn = if (currentTurn == null || currentTurn!!.done) {
                TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
            } else currentTurn!!
            turn.audioSent = true
            syncTurnLocked(turn)
            turnId = turn.id
            q = turn.question.toString().trim()
            a = turn.answer.toString().trim()
        }
        playout.pushAudio(turnId, samples, rate, q, a)
    }

    private fun finishModelTurn() {
        val turnId = synchronized(stateLock) {
            carryByte = -1
            val turn = currentTurn ?: return
            turn.done = true
            syncTurnLocked(turn)
            turn.id
        }
        playout.finishAudio(turnId)
    }

    private fun interruptTurn() {
        idleTurnJob?.cancel()
        synchronized(stateLock) {
            carryByte = -1
            val cur = currentTurn
            if (cur != null && (cur.audioSent || cur.answer.isNotEmpty() || cur.actions.isNotEmpty())) {
                cur.done = true
            }
        }
        playout.interrupt()
    }

    private fun ensureTurnLocked(): TurnState {
        val cur = currentTurn
        if (cur != null && !cur.done) return cur
        return TurnState(photo = if (vision) latestFrame else null).also { currentTurn = it }
    }

    private fun syncTurnLocked(turn: TurnState) {
        val q = turn.question.toString().trim()
        val a = turn.answer.toString().trim()
        if (q.isEmpty() && a.isEmpty() && turn.actions.isEmpty() && !turn.audioSent) return
        playout.recordTurn(
            turnId = turn.id,
            startedAt = turn.startedAt,
            question = q.ifEmpty { "…" },
            answer = a,
            photo = turn.photo,
            remembered = turn.remembered.toList(),
            actions = turn.actions.toList(),
        )
    }

    private companion object {
        const val GEMINI_WS_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        const val DEFAULT_GPT_LIVE_BACKEND = "gpt-6-luna"
        const val HANDSHAKE_TIMEOUT_MS = 12_000L
        const val GEMINI_VIDEO_INTERVAL_MS = 1_000L
        const val GPT_LIVE_AUDIO_IDLE_MS = 650L
        const val MIN_VISION_GAP_MS = 2_500L

        // ~8 seconds of 24 kHz 16-bit mono PCM held while the WebSocket shakes hands.
        const val MAX_EARLY_BYTES = 24_000 * 2 * 8

    }
}

/** This client for a live model's WebSocket: open for as long as the session lasts, pinged so the network keeps it. */
internal fun OkHttpClient.liveSocket(): OkHttpClient = newBuilder().followSslRedirects(true)
    .connectTimeout(10, TimeUnit.SECONDS)
    .writeTimeout(10, TimeUnit.SECONDS)
    .readTimeout(0, TimeUnit.MILLISECONDS)
    .pingInterval(20, TimeUnit.SECONDS)
    .build()
