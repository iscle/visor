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
import com.macedonga.visor.data.assistant.api.SessionMessage
import com.macedonga.visor.data.assistant.api.Typed
import com.macedonga.visor.data.assistant.api.toArguments
import com.macedonga.visor.data.assistant.api.toElement
import com.macedonga.visor.data.assistant.api.liveError
import com.macedonga.visor.data.coroutines.Owner
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.Provider
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.isLiveModelId
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import java.net.URLEncoder
import java.util.Base64
import java.util.Locale
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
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

internal fun Provider.liveProtocol(model: String): LiveProtocol = when {
    this == Provider.GEMINI -> LiveProtocol.GEMINI
    model.trim().lowercase().startsWith("gpt-live") -> LiveProtocol.OPENAI_GPT_LIVE
    else -> LiveProtocol.OPENAI_REALTIME
}

private fun toWsBase(httpBase: String): String {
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
    private val protocol = provider.liveProtocol(model)
    private val vision = config.vision && provider != Provider.GROK
    private val webSearch =
        config.webSearch && (provider == Provider.GEMINI || provider == Provider.OPENAI || provider == Provider.GROK)

    private val scope =
        CoroutineScope(SupervisorJob(parentScope.coroutineContext[Job]) + parentScope.coroutineContext)
    private val client = httpClient
    private val inputRate = if (protocol == LiveProtocol.GEMINI) 16_000 else 24_000
    private val minSendBytes = inputRate / 25 * 2

    // Set once, by close(); read anywhere.
    private val closed = AtomicBoolean(false)

    // The first handshake, which start() waits for; a resume waits on a fresh one.
    private val handshake = CompletableDeferred<Unit>()

    // Everything below is touched only on [owner]: OkHttp's listener, the microphone, the timers and the tool calls
    // each hand it their part, so they apply in the order they came and never interleave.
    private val micResampler = PcmResampler(16_000, inputRate)

    // Coalesce microphone audio to ~40 ms frames and hold early speech while the handshake finishes.
    private var micStaging = ByteArray(0)
    private val earlyAudio = ArrayDeque<ByteArray>()
    private var earlyBytes = 0
    private var ws: WebSocket? = null
    private var readyDeferred = handshake
    private var ready = false
    private var videoJob: Job? = null
    private var idleTurnJob: Job? = null
    private var lastAudioDeltaMs = 0L
    private var activeToolCalls = 0
    private var resumptionHandle: String? = null
    private var latestFrame: ByteArray? = null
    private var legacyRealtimeRetried = false
    private var lastVisionSentMs = 0L

    // The socket a session.update went out on, by the server's word or the wait for it.
    private var updateSentOn: WebSocket? = null

    // A socket whose event threw: it failed then, as OkHttp fails one whose listener throws.
    private var failedSocket: WebSocket? = null
    private val turns = LiveTurns(playout) { if (vision) latestFrame else null }

    // An actor, not a Mutex: OkHttp's thread and the microphone's hand over events and must not wait. Last, so all
    // it touches exists when it starts.
    private val owner = Owner(scope, onEnd = ::shutDown)

    /** Opens the WebSocket and waits for the session handshake (`setupComplete`, `session.started`, or `session.updated`). */
    suspend fun start() {
        own { connect(resuming = false) }
        // A plain error, not a cancellation: the caller falls back to speech recognition on it.
        withTimeoutOrNull(HANDSHAKE_TIMEOUT_MS) { handshake.await() }
            ?: throw IllegalStateException("no handshake in ${HANDSHAKE_TIMEOUT_MS / 1000} s")
        if (vision) own {
            videoJob = scope.launch { refreshFrames() }
        }
    }

    /** 16 kHz mono PCM from the glasses' s0 Opus microphone stream. */
    fun hearPcm16k(samples: ShortArray) {
        if (closed.get() || samples.isEmpty()) return
        // Read after this returns: a copy, in case the caller reuses its buffer.
        val heard = samples.copyOf()
        own { stage(heard) }
    }

    /** Ends the session: the owner runs out what it was given, unanswered, then shuts the socket and ends. */
    fun close() {
        if (!closed.compareAndSet(false, true)) return
        playout.interrupt()
        owner.close()
    }

    /** [block] on the owner, unless the session has closed by then. */
    private fun own(block: () -> Unit) {
        owner.post { if (!closed.get()) block() }
    }

    /** An event from [socket], on the owner; a throw fails the socket, as OkHttp does with a listener's. */
    private fun fromSocket(socket: WebSocket, block: () -> Unit) = own {
        if (socket === failedSocket) return@own
        try {
            block()
        } catch (e: Exception) {
            failedSocket = socket
            socket.cancel()
            failed(socket, e, null)
        }
    }

    // On the owner, last: after close(), or once the scope has gone.
    private fun shutDown() {
        closed.set(true)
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
        scope.cancel()
    }

    private fun stage(samples: ShortArray) {
        val resampled = micResampler.push(samples)
        if (resampled.isEmpty()) return
        micStaging += resampled.toPcmBytes()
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
        sendAudioChunk(chunk)
    }

    private fun connect(resuming: Boolean) {
        if (resuming) {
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

    // OkHttp's thread only hands over: the owner does the rest, in the order the events came.
    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) = fromSocket(webSocket) { opened(webSocket) }

        override fun onMessage(webSocket: WebSocket, text: String) =
            fromSocket(webSocket) { handleMessage(webSocket, text) }

        // Gemini BidiGenerateContent delivers UTF-8 JSON inside binary WebSocket frames.
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
            val text = bytes.utf8()
            fromSocket(webSocket) { handleMessage(webSocket, text) }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(code, null) }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) = own {
            if (webSocket !== failedSocket) closedBy(webSocket, code, reason)
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) = own {
            if (webSocket !== failedSocket) failed(webSocket, t, response)
        }
    }

    private fun opened(webSocket: WebSocket) {
        when (protocol) {
            LiveProtocol.GEMINI -> sendGeminiSetup(webSocket)
            LiveProtocol.OPENAI_GPT_LIVE -> sendGptLiveStart(webSocket)
            LiveProtocol.OPENAI_REALTIME -> {
                // OpenAI and Grok send session.created first; if a compatible server stays quiet, send session.update anyway.
                scope.launch {
                    delay(700)
                    own {
                        if (ws === webSocket && updateSentOn !== webSocket) {
                            updateSentOn = webSocket
                            sendRealtimeUpdate(webSocket, legacy = false)
                        }
                    }
                }
            }
        }
    }

    private fun closedBy(webSocket: WebSocket, code: Int, reason: String) {
        if (ws !== webSocket) return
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

    private fun failed(webSocket: WebSocket, t: Throwable, response: Response?) {
        if (ws !== webSocket) return
        val detail =
            response?.let { "HTTP ${it.code}" } ?: (t.message ?: t.javaClass.simpleName)
        if (!readyDeferred.isCompleted) {
            readyDeferred.completeExceptionally(IllegalStateException(detail, t))
            return
        }
        playout.note("Live AI: live connection failed ($detail)")
        onSessionFailed(detail)
    }

    private fun markReady() {
        ready = true
        val pending = earlyAudio.toList()
        earlyAudio.clear()
        earlyBytes = 0
        readyDeferred.complete(Unit)
        playout.note("Live AI: $model is listening")
        for (chunk in pending) sendAudioChunk(chunk)
    }

    private fun sendAudioChunk(pcmBytes: ByteArray) {
        val socket = ws ?: return
        if (!ready || pcmBytes.isEmpty()) return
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
            if (jpeg != null) own {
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
            config.provider == Provider.OPENAI && it.isNotBlank() && !it.isLiveModelId()
        }
            ?: DEFAULT_GPT_LIVE_BACKEND
        val tools = serverTools() + toolset.functions.map { it.toElement() }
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
        if (webSearch) listOf(Typed("web_search").toElement()) else emptyList()

    private fun sendRealtimeUpdate(socket: WebSocket, legacy: Boolean) {
        val functions = toolset.functions.map { it.toElement() }.ifEmpty { null }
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

    private fun handleMessage(socket: WebSocket, raw: String) {
        if (raw.isBlank()) return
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
                ) else handleRealtime(socket, event, raw)
            }
        }
    }

    private fun handleGemini(socket: WebSocket, event: GeminiLiveEvent) {
        if (event.setupComplete != null) {
            markReady()
            return
        }
        if (event.error is JsonObject) {
            val msg = event.error.liveError(event.error.toString())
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
                turns.appendUser(delta, replace = false)
            }
            sc.outputTranscription?.text?.takeIf { it.isNotEmpty() }?.let { delta ->
                turns.appendAssistant(delta, replace = false)
            }
            for (inline in sc.modelTurn?.parts.orEmpty().mapNotNull { it.inlineData }) {
                if (inline.mimeType.startsWith("audio/pcm") && inline.data.isNotEmpty()) turns.pushPcm(
                    Base64.getDecoder().decode(inline.data),
                    24_000
                )
            }
            if (sc.turnComplete) {
                turns.finish()
            }
        }
        event.toolCall?.functionCalls?.takeIf { it.isNotEmpty() }?.let { calls ->
            activeToolCalls++
            scope.launch {
                try {
                    val results = calls.map {
                        GeminiResult(
                            it,
                            runToolAndRecord(it.name, it.arguments).result
                        )
                    }
                    val response = VisorJson.encodeToString(
                        GeminiLiveMessage(toolResponse = GeminiLiveMessage.ToolResponse(results))
                    )
                    // The socket as it is now: a resume may have replaced the one that asked.
                    own { ws?.send(response) }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    playout.note("Live AI: tool execution failed: ${e.message}")
                } finally {
                    own { activeToolCalls-- }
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
                    val wasNew = turns.isFreshUserTurn()
                    if (wasNew && playout.isSpeaking) interruptTurn()
                    turns.appendUser(delta, replace = false)
                    if (wasNew && vision) sendVisionFrame(socket, "response.item.create")
                }
            }

            "session.output_transcript.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) turns.appendAssistant(delta, replace = false)
            }

            "session.output_audio.delta" -> {
                val b64 = event.audio.ifEmpty { event.delta }
                if (b64.isNotEmpty()) {
                    turns.pushPcm(Base64.getDecoder().decode(b64), 24_000)
                    scheduleGptLiveTurnEnd()
                }
            }

            "response.event" -> {
                val inner = event.event ?: return
                when (inner.type) {
                    "response.output_item.done" -> inner.item?.let(turns::collect)
                    "response.done" -> {
                        inner.response?.output?.forEach(turns::collect)
                        val calls = turns.drainCalls()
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
                val msg = event.error.liveError(raw)
                if (!readyDeferred.isCompleted) readyDeferred.completeExceptionally(
                    IllegalStateException(msg)
                )
                else playout.note("Live AI: $msg")
            }
        }
    }

    private fun handleRealtime(socket: WebSocket, event: RealtimeEvent, raw: String) {
        when (event.type) {
            "session.created" -> {
                updateSentOn = socket
                sendRealtimeUpdate(socket, legacy = false)
                // Minimal compatible servers may not emit session.updated; mark ready shortly if no error came.
                scope.launch {
                    delay(1_200)
                    own { if (ws === socket && !readyDeferred.isCompleted) markReady() }
                }
            }

            "session.updated" -> markReady()
            "input_audio_buffer.speech_started" -> {
                val wasSpeaking = playout.isSpeaking
                interruptTurn()
                if (wasSpeaking) socket.send(VisorJson.encodeToString(Typed("response.cancel")))
                turns.startNewUserTurn()
                if (vision) sendVisionFrame(socket, "conversation.item.create")
            }

            "conversation.item.input_audio_transcription.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) turns.appendUser(
                    delta,
                    replace = false,
                    itemId = event.itemId
                )
            }

            "conversation.item.input_audio_transcription.completed" -> {
                val text = event.transcript.trim()
                if (text.isNotEmpty()) turns.appendUser(
                    text,
                    replace = true,
                    itemId = event.itemId
                )
            }

            "response.output_audio_transcript.delta", "response.audio_transcript.delta" -> {
                val delta = event.delta
                if (delta.isNotEmpty()) turns.appendAssistant(delta, replace = false)
            }

            "response.output_audio_transcript.done", "response.audio_transcript.done" -> {
                val text = event.transcript.trim()
                if (text.isNotEmpty()) turns.appendAssistant(text, replace = true)
            }

            "response.output_audio.delta", "response.audio.delta" -> {
                val b64 = event.delta
                if (b64.isNotEmpty()) turns.pushPcm(Base64.getDecoder().decode(b64), 24_000)
            }

            "response.output_audio.done", "response.audio.done" -> {
                turns.currentId?.let(playout::finishAudio)
            }

            "response.output_item.done" -> event.item?.let(turns::collect)
            "response.function_call_arguments.done" -> {
                val callId = event.callId
                val name = event.name
                if (callId.isNotEmpty() && name.isNotEmpty()) turns.call(callId, name, event.arguments)
            }

            "response.done" -> {
                event.response?.output?.forEach(turns::collect)
                val calls = turns.drainCalls()
                if (calls.isNotEmpty()) {
                    runOpenAiToolCalls(socket, calls, itemCreateType = "conversation.item.create")
                } else {
                    turns.finish()
                }
            }

            "error" -> {
                val msg = event.error.liveError(raw)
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

    private fun runOpenAiToolCalls(
        socket: WebSocket,
        calls: List<LiveTurns.CallSpec>,
        itemCreateType: String
    ) {
        activeToolCalls++
        scope.launch {
            try {
                var attachedPhoto: ByteArray? = null
                for (call in calls) {
                    val outcome = runToolAndRecord(call.name, call.arguments.toArguments())
                    socket.send(
                        VisorJson.encodeToString(
                            ItemCreate(
                                itemCreateType,
                                FunctionOutput(call.id, outcome.result.text).toElement()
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
                own { activeToolCalls-- }
            }
        }
    }

    // Off the owner: the tool and the camera take their time, and the owner is asked only for its part.
    private suspend fun runToolAndRecord(name: String, args: JsonObject): LiveToolOutcome {
        val latest = if (vision) {
            val fresh = runSuspendCatching { frameProvider() }.getOrNull()
            owner.ask {
                if (fresh != null) latestFrame = fresh
                latestFrame
            }
        } else null
        val outcome = toolset.call(name, args, latest)
        // Recorded before the caller sends the result.
        owner.ask { if (!closed.get()) turns.record(outcome) }
        return outcome
    }

    private fun sendVisionFrame(socket: WebSocket, itemCreateType: String) {
        val now = System.currentTimeMillis()
        if (now - lastVisionSentMs < MIN_VISION_GAP_MS) return
        lastVisionSentMs = now
        scope.launch {
            val fresh = runSuspendCatching { frameProvider() }.getOrNull()
            own {
                if (fresh != null) latestFrame = fresh
                val jpeg = latestFrame ?: return@own
                turns.seen(jpeg)
                sendImageItem(socket, itemCreateType, jpeg)
            }
        }
    }

    private fun sendImageItem(socket: WebSocket, itemCreateType: String, jpeg: ByteArray) {
        val dataUrl = "data:image/jpeg;base64," + Base64.getEncoder().encodeToString(jpeg)
        val item = MessageItem(
            listOf(
                InputText("Current view from the wearer's glasses.").toElement(),
                InputImage(dataUrl).toElement()
            )
        )
        socket.send(VisorJson.encodeToString(ItemCreate(itemCreateType, item.toElement())))
    }

    private fun scheduleGptLiveTurnEnd() {
        lastAudioDeltaMs = System.nanoTime() / 1_000_000
        // Two deltas start one wait, not two.
        if (idleTurnJob?.isActive == true) return
        idleTurnJob = scope.launch {
            val wait = coroutineContext.job
            while (isActive && !closed.get()) {
                delay(150)
                // Asked on the owner, which may have cancelled this wait since: then it does nothing.
                val ended = owner.ask {
                    val idleMs = System.nanoTime() / 1_000_000 - lastAudioDeltaMs
                    val quiet = wait.isActive && !closed.get() && idleMs >= GPT_LIVE_AUDIO_IDLE_MS && activeToolCalls == 0
                    if (quiet) turns.finish()
                    quiet
                }
                if (ended) return@launch
            }
        }
    }

    private fun interruptTurn() {
        idleTurnJob?.cancel()
        turns.interrupt()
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
