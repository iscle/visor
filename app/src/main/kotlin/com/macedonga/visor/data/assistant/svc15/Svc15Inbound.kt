package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.CustomWakeWord
import com.macedonga.visor.data.assistant.DefaultAssistantConfigRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.DefaultVoiceNoteRepository
import com.macedonga.visor.data.assistant.EV_ACTION_FULFILLMENT_REQUEST
import com.macedonga.visor.data.assistant.EV_ACTION_FULFILLMENT_RESPONSE
import com.macedonga.visor.data.assistant.EV_CARBON_CROSS_SURFACE
import com.macedonga.visor.data.assistant.EV_DEVICE_VOICE_STATE
import com.macedonga.visor.data.assistant.EV_EXTERNAL_TRANSCRIPTION_REQUEST
import com.macedonga.visor.data.assistant.EV_FRAME_KEEP_ALIVE_RESPONSE
import com.macedonga.visor.data.assistant.EV_FULFILLMENT_REQUEST
import com.macedonga.visor.data.assistant.EV_KEEP_MWA_ALIVE
import com.macedonga.visor.data.assistant.EV_MCP_REQUEST_ACK
import com.macedonga.visor.data.assistant.EV_MCP_RESPONSE
import com.macedonga.visor.data.assistant.EV_MMAI_INTERACTION_REQUEST
import com.macedonga.visor.data.assistant.EV_MWA_VOICE_INTERACTION_CLOSE_REQUEST
import com.macedonga.visor.data.assistant.EV_REMOTE_IMAGE_CAPTURE_RESPONSE
import com.macedonga.visor.data.assistant.EV_REMOTE_INTENT_RESPONSE
import com.macedonga.visor.data.assistant.EV_REMOTE_INTERACTION_COMPLETE
import com.macedonga.visor.data.assistant.EV_SESSION_MODE_UPDATE_RESPONSE
import com.macedonga.visor.data.assistant.EV_SESSION_STATE_UPDATE
import com.macedonga.visor.data.assistant.EV_START_OF_USER_SPEECH
import com.macedonga.visor.data.assistant.EV_START_REMOTE_INTERACTION
import com.macedonga.visor.data.assistant.EV_WW_VERIFICATION_COMPLETE
import com.macedonga.visor.data.assistant.GlassesOcr
import com.macedonga.visor.data.assistant.LiveAi
import com.macedonga.visor.data.assistant.MT_ACTIVE_DEVICE_STATE_REQUEST
import com.macedonga.visor.data.assistant.MT_ACTIVE_DEVICE_STATE_RESPONSE
import com.macedonga.visor.data.assistant.MT_ASSISTANT_READY
import com.macedonga.visor.data.assistant.MT_ENVELOPE
import com.macedonga.visor.data.assistant.MT_ENVELOPE_ACK
import com.macedonga.visor.data.assistant.MT_INCOMING_NOTIFICATION_RESPONSE
import com.macedonga.visor.data.assistant.MT_INIT_MESSAGE_RESPONSE
import com.macedonga.visor.data.assistant.MT_INIT_STREAM_RESPONSE
import com.macedonga.visor.data.assistant.MT_MMAI_ENABLED
import com.macedonga.visor.data.assistant.MT_NET_EVENT
import com.macedonga.visor.data.assistant.MT_RESOURCE_SNAPSHOT_REQUEST
import com.macedonga.visor.data.assistant.MT_RESOURCE_SYNC_ACK
import com.macedonga.visor.data.assistant.MT_RUNNING_LOCALE
import com.macedonga.visor.data.assistant.MT_SEGMENTED_BUFFER
import com.macedonga.visor.data.assistant.MT_SEGMENTED_HEADER
import com.macedonga.visor.data.assistant.MT_START_INTERACTION
import com.macedonga.visor.data.assistant.MT_STREAM_AUDIO
import com.macedonga.visor.data.assistant.MT_STREAM_CONSUMED
import com.macedonga.visor.data.assistant.MT_STREAM_END
import com.macedonga.visor.data.assistant.MT_STREAM_HEADER
import com.macedonga.visor.data.assistant.MT_STREAM_STATUS
import com.macedonga.visor.data.assistant.MT_TIME_STRETCH_ENABLED
import com.macedonga.visor.data.assistant.MT_TTS_BUFFER_CONFIG
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.assistant.Visual
import com.macedonga.visor.data.assistant.asStruct
import com.macedonga.visor.data.assistant.asText
import com.macedonga.visor.data.assistant.deepText
import com.macedonga.visor.data.assistant.describeRead
import com.macedonga.visor.data.assistant.hexHead
import com.macedonga.visor.data.assistant.isUuid
import com.macedonga.visor.data.assistant.protoText
import com.macedonga.visor.data.glasses.protocol.Thrift
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.proto.meta.assistant.AudioStreamerSpec
import com.macedonga.visor.data.proto.meta.assistant.InitChannelResponse
import com.macedonga.visor.data.proto.meta.assistant.MessageEnvelope
import com.macedonga.visor.data.proto.meta.assistant.MwaResourceSnapshotRequest
import com.macedonga.visor.data.proto.meta.assistant.MwaResourceSyncAck
import com.macedonga.visor.data.proto.meta.assistant.SegmentedMessageBuffer
import com.macedonga.visor.data.proto.meta.assistant.SegmentedMessageHeader
import com.macedonga.visor.data.proto.meta.assistant.VoiceStreamHeader
import com.macedonga.visor.data.proto.meta.assistant.activeDeviceStateResponse
import com.macedonga.visor.data.proto.meta.assistant.messageAck
import com.macedonga.visor.domain.model.assistant.LiveAiPhase
import com.macedonga.visor.domain.model.assistant.TurnProblem
import com.macedonga.visor.domain.model.assistant.TurnRecord
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What the glasses send on svc15: registration answers, the microphone, ev57 questions and the events around them. */
internal class Svc15Inbound(
    private val store: DefaultAssistantConfigRepository,
    private val diary: DefaultDiaryRepository,
    private val session: Svc15Session,
    private val language: AssistantLanguage,
    private val wake: WakePhrase,
    private val wire: Svc15Wire,
    private val photos: QuestionPhotos,
    private val tools: GlassesToolCalls,
    private val turns: TurnBook,
    private val answering: Answering,
    private val actions: VoiceActions,
    private val listener: MicListener,
    private val questions: PhoneQuestions,
    private val liveAi: LiveAi,
    private val wakeWord: CustomWakeWord,
    private val fulfilment: ActionFulfilment,
    private val resources: ResourceSync,
    /** A voice note's audio, which comes on this stream: true when the note took it. */
    private val voiceNote: (Int, ByteArray) -> Boolean,
    /** The connected glasses have a display. */
    private val display: () -> Boolean,
    private val oxide: Svc15Codec,
    private val thrift: Thrift,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) {
    suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val l = session.link ?: return
        // The Wi-Fi session gets this responder too; only the link we registered on is ours.
        if (connection !== l.mux) return
        val payload = message.payload
        when (val type = message.info.messageType) {
            // An InitChannelResponse, or the bare version in 4 bytes of their byte order; nothing is version 0.
            MT_INIT_MESSAGE_RESPONSE -> {
                session.protocol(
                    l, when {
                        payload.size > 4 -> runCatching { InitChannelResponse.parseFrom(payload).protocolVersion }.getOrDefault(
                            0
                        )

                        payload.size == 4 -> ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN).int
                        else -> 0
                    }
                )
                l.m0Answered.complete(Unit)
            }

            MT_INIT_STREAM_RESPONSE -> l.s0Answered.complete(Unit)
            MT_RUNNING_LOCALE -> {
                session.glassesLocale(l, parseLocale(payload))
                say(
                    "The glasses' assistant speaks ${l.glassesLocale.getDisplayName(Locale.ENGLISH)}" +
                            if (l.foreign) "; Visor hears and answers in ${
                                l.locale.getDisplayName(
                                    Locale.ENGLISH
                                )
                            }" else ""
                )
                language.glassesLanguage.update { l.glassesLocale.toLanguageTag() }
                language.prepareSpeech(language.spoken(l))
            }

            MT_STREAM_HEADER -> {
                val header = VoiceStreamHeader.parseFrom(payload)
                val stream = header.streamId
                val interaction = header.interactionId
                // Short ids are real: Orca sends "2" (#145).
                if (stream.isNotBlank()) session.stream(l, interaction, stream)
                // Audio of another kind than the decoder's would be noise to the recogniser and the model.
                val refused = micRefusal(header)
                l.micRefused = refused != null
                if (refused != null) return say("The microphone for $interaction sends $refused; not listening to it")
                if (liveAi.active) liveAi.onMicHeader(payload.hexHead()) else listener.listen(l, interaction)
            }
            // The microphone: Live AI's, or one turn's, which the server may have to recognise itself.
            MT_STREAM_AUDIO, 0 -> if (l.micRefused) Unit else if (liveAi.active) liveAi.onMic(payload) else session.ears?.hear(payload)
            MT_STREAM_END -> session.streamEnded(l)

            MT_STREAM_STATUS -> streamStatus(payload.decodeToString())
            // A custom wake word sample, recorded on the glasses for an enrolment.
            // A voice note's header and, while one is recorded, its audio; otherwise a custom wake word sample.
            DefaultVoiceNoteRepository.MT_HEADER -> voiceNote(type, payload)
            CustomWakeWord.MT_ENROLLMENT_HEADER, CustomWakeWord.MT_STREAMER_DATA, CustomWakeWord.MT_STREAMER_END ->
                if (!voiceNote(type, payload)) wakeWord.onStream(type, payload)

            MT_ENVELOPE -> envelope(l, payload)
            MT_ACTIVE_DEVICE_STATE_REQUEST -> l.m0?.let { m0 ->
                l.mux.send(
                    m0,
                    activeDeviceStateResponse { isActive = true }.toByteArray(),
                    messageType = MT_ACTIVE_DEVICE_STATE_RESPONSE
                )
            }

            MT_RESOURCE_SNAPSHOT_REQUEST -> {
                val m0 = l.m0 ?: return
                val request = runCatching { MwaResourceSnapshotRequest.parseFrom(payload) }.getOrNull()
                    ?: return say("An unreadable resource snapshot request")
                scope.launch { resources.snapshot(l, m0, request.requestId) }
            }

            MT_RESOURCE_SYNC_ACK -> {
                val sync = runCatching { MwaResourceSyncAck.parseFrom(payload).syncId }.getOrDefault("")
                say("The glasses acknowledged resource sync $sync${if (resources.acked(sync)) "" else ", which nothing waited for"}")
            }
            // Some glasses send the same messages bare, without the envelope.
            MT_NET_EVENT, MT_START_INTERACTION, MT_SEGMENTED_HEADER, MT_SEGMENTED_BUFFER -> inner(
                l,
                type,
                payload
            )

            MT_TIME_STRETCH_ENABLED, MT_TTS_BUFFER_CONFIG, MT_MMAI_ENABLED, MT_ASSISTANT_READY, MT_STREAM_CONSUMED,
            MT_INCOMING_NOTIFICATION_RESPONSE -> Unit

            else -> say("Message type $type, ${payload.size} bytes ${payload.hexHead()}")
        }
    }

    private suspend fun envelope(l: Svc15Link, payload: ByteArray) {
        val m0 = l.m0 ?: return
        val env = MessageEnvelope.parseFrom(payload)
        // Unacked, the glasses resend the same envelope for minutes. Id 0 is left out of the envelope, and out of its
        // ack as the Meta app writes it, but acked all the same.
        l.mux.send(
            m0,
            messageAck { if (env.messageId != 0) messageId = env.messageId }.toByteArray(),
            messageType = MT_ENVELOPE_ACK
        )
        inner(l, env.messageType, env.buffer.toByteArray())
    }

    /** A start of interaction or a NetEvent, from an envelope or sent bare. */
    private suspend fun inner(l: Svc15Link, type: Int, blob: ByteArray) {
        val m0 = l.m0 ?: return
        if (type == MT_START_INTERACTION) return startInteraction(l, m0, blob)
        if (type == MT_SEGMENTED_HEADER || type == MT_SEGMENTED_BUFFER) return segment(
            l,
            type,
            blob
        )
        if (type != MT_NET_EVENT) {
            say("An envelope carrying type $type, ${blob.size} bytes ${blob.hexHead()}")
            return
        }
        val event = try {
            oxide.parseNetEvent(blob)
        } catch (error: Exception) {
            say("An unreadable event (${error.message})")
            return
        }
        when (event.id) {
            EV_WW_VERIFICATION_COMPLETE -> {
                val fields = runCatching { thrift.loads(event.body) }.getOrDefault(emptyMap())
                val partner = l.partnerSessions[fields[1].asText()] ?: return
                if (!l.ended(partner)) partner.wake.complete(true)
                if (l.verified(partner)) say("3p: wake verified for session ${partner.id}")
            }

            EV_SESSION_MODE_UPDATE_RESPONSE -> {
                val fields = runCatching { thrift.loads(event.body) }.getOrDefault(emptyMap())
                val id = fields[1].asText()
                // Mode 2 is LIVE_AI: no speech confirmation, the session is the server's to serve.
                if (fields[2] == MODE_LIVE_AI) {
                    l.partnerSessions.values.forEach(l::end)
                    session.partner(l, null)
                    liveAi.onModeLiveAi(id, fields)
                    return
                }
                if (liveAi.active) liveAi.end("the session went back to mode ${fields[2]}")
                // The glasses wait for this confirmation before they hand over the transcript.
                val interaction = l.partnerInteraction(id)
                if (interaction.isNotEmpty() && l.speechStarted.add(interaction)) {
                    l.mux.send(
                        m0,
                        oxide.netEvent(
                            EV_START_OF_USER_SPEECH,
                            ThriftWriter().str(1, interaction).done()
                        ),
                        messageType = MT_NET_EVENT
                    )
                }
            }

            EV_SESSION_STATE_UPDATE -> {
                wire.mirrorState(l, m0, event.body)
                val state = runCatching { thrift.loads(event.body) }.getOrDefault(emptyMap())
                if (state[1] in PARTNER_END_STATES) {
                    l.partnerSessions.values.forEach(l::end)
                }
                if (liveAi.active && state[2] == 0L) liveAi.end("the session closed")
            }

            EV_REMOTE_INTERACTION_COMPLETE -> {
                val fields = runCatching { thrift.loads(event.body) }.getOrDefault(emptyMap())
                fields[1].asText().takeIf { it.isNotEmpty() }?.let {
                    val interaction = l.partnerInteraction(it)
                    l.closed.add(interaction)
                    // A completed turn is closed, which with its answer lets the session take the next; a failed one ends it.
                    l.partnerSession(it)?.let { partner ->
                        if (it == partner.id || (interaction == partner.interaction && fields[2] != REMOTE_SUCCESS)) l.end(
                            partner
                        )
                    }
                }
                say("Remote interaction complete ${fields.deepText()}")
                liveAi.end("the glasses completed the interaction")
            }

            EV_FRAME_KEEP_ALIVE_RESPONSE, EV_KEEP_MWA_ALIVE -> Unit
            // An action the glasses leave to the phone; they wait for its outcome, a refusal included.
            EV_ACTION_FULFILLMENT_REQUEST -> {
                val request = runCatching { thrift.loads(event.body) }.getOrDefault(emptyMap())
                scope.launch {
                    val outcome = fulfilment.fulfil(request)
                    say("Action for ${outcome.interaction} (contract \"${outcome.contract}\"): ${if (outcome.success) "done" else "refused, ${outcome.error}"}")
                    l.mux.send(
                        m0,
                        oxide.netEvent(EV_ACTION_FULFILLMENT_RESPONSE, fulfilment.response(outcome)),
                        messageType = MT_NET_EVENT
                    )
                }
            }

            EV_MWA_VOICE_INTERACTION_CLOSE_REQUEST -> voiceInteractionClosed(l, event.body)
            EV_FULFILLMENT_REQUEST -> fulfillmentRequest(l, event.body)
            EV_MMAI_INTERACTION_REQUEST -> mmaiRequest(l, event.body)
            EV_DEVICE_VOICE_STATE -> voiceState(event.body)
            EV_REMOTE_IMAGE_CAPTURE_RESPONSE -> imageCaptured(l, event.body)

            CustomWakeWord.EV_RESULT -> wakeWord.onResult(
                runCatching { thrift.loads(event.body) }.getOrDefault(
                    emptyMap()
                )
            )
            // ev387 acknowledges a tool call; ev396 is the tool registry sync sent at connect: nothing to answer.
            EV_MCP_REQUEST_ACK, EV_CARBON_CROSS_SURFACE -> Unit
            EV_EXTERNAL_TRANSCRIPTION_REQUEST -> externalTranscription(l, event.body)
            EV_MCP_RESPONSE -> tools.glassesReply(l, event.body)
            EV_REMOTE_INTENT_RESPONSE -> tools.handoverReply(l, event.body)
            else -> say(
                "${oxide.eventName(event.id)} (${event.id}), ${event.body.size} bytes ${
                    event.body.protoText()
                }"
            )
        }
    }

    /** 1023 StartInteraction: Live AI's, a typed question's, a 3p session's, or a plain turn. */
    private suspend fun startInteraction(l: Svc15Link, m0: Int, blob: ByteArray) {
        val fields = runCatching { thrift.loads(blob) }.getOrDefault(emptyMap())
        // After a switch to LIVE_AI the next interaction is the session's.
        if (fields[5] == LIVE_AI_USE_CASE || liveAi.phase.value == LiveAiPhase.STARTING) {
            session.endPartner(l)
            liveAi.onStartInteraction(fields, language.spoken(l))
            return
        }
        // Use case 7 opens a session ("SCI", English): there the glasses never speak text from the phone.
        session.sessionTurn(l, fields[5] == SESSION_USE_CASE)
        val id = fields[1].asText()
        l.rememberKillswitch(id, namedKillswitch(fields))
        // On a voice's session turns the glasses never speak the phone's text, so the phone speaks; a plain turn undoes it.
        fields[4].asText().takeIf { it.isNotEmpty() && !it.startsWith("3p_") }?.let { voice ->
            val marked = voice in store.sessionVoices.value
            if (l.sessionTurn && !marked) {
                store.markSessionVoice(voice)
                say("$voice runs session turns: the phone speaks")
            } else if (!l.sessionTurn && marked) {
                store.forgetSessionVoice(voice)
                say("$voice runs plain turns again")
            }
        }
        // 55 isTranscriptionRequest: a turn that starts from text, as the question typed in the app does.
        if (fields[55] == true && id.isNotEmpty()) questions.typedStarted(l, id)
        say("Start interaction ${fields.deepText()}")
        val serverAsrContext = fields[18].asStruct()
        if (serverAsrContext[30].asText().startsWith("3p_")) {
            startPartner(l, m0, id, serverAsrContext[40].asText())
        } else {
            session.endPartner(l)
        }
    }

    /** A 3p session's first turn [interaction]: confirmed to the glasses with ev337 and ev71. */
    private suspend fun startPartner(l: Svc15Link, m0: Int, sessionId: String, interaction: String) {
        if (sessionId.isBlank() || interaction.isBlank() || interaction == sessionId) {
            l.drop(sessionId)
            return say("3p: missing or colliding initInteractionId for session $sessionId; dropped")
        }
        val known = l.partnerSessions[sessionId]
        if (known != null) {
            if (known.initialInteraction != interaction) say("3p: conflicting start for session $sessionId; dropped")
            return
        }
        if (l.sessionOf.containsKey(interaction) || l.partnerSessions.containsKey(interaction) || sessionId in l.partnerTurns) {
            l.drop(sessionId)
            return say("3p: reused session or interaction ID; dropped")
        }
        l.partnerSessions.values.forEach(l::end)
        val partner = PartnerSession(sessionId, interaction)
        l.partnerSessions[sessionId] = partner
        session.partner(l, partner)
        l.sessionOf[interaction] = sessionId
        l.partnerTurns.add(interaction)
        val body = ThriftWriter().str(1, interaction).done()
        l.mux.send(m0, oxide.netEvent(EV_START_REMOTE_INTERACTION, body), messageType = MT_NET_EVENT)
        l.mux.send(m0, oxide.netEvent(EV_START_OF_USER_SPEECH, body), messageType = MT_NET_EVENT)
        l.speechStarted.add(interaction)
        say("3p: sent ev337 and ev71 for $interaction in session $sessionId")
    }

    /**
     * ev59 MwaVoiceInteractionCloseRequest {1 interactionId, 2 audioLogData {3 transcription}}: the glasses end a turn. One
     * they never asked about they did themselves, as "play something": it goes in the diary with its words.
     */
    private fun voiceInteractionClosed(l: Svc15Link, body: ByteArray) {
        val f = runCatching { thrift.loads(body) }.getOrNull() ?: return
        val id = f[1].asText().takeIf { it.isNotEmpty() } ?: return
        val interaction = l.partnerInteraction(id)
        l.closed.add(interaction)
        val partner = l.partnerSession(id) ?: l.currentPartner
        if (partner != null) {
            if (id == partner.id) l.end(partner)
            if (!l.verified(partner) || interaction !in l.partnerTurns) return
        }
        val words = f[2].asStruct()[3].asText().trim()
        if (interaction in l.claimed || words.isEmpty() || wake.isWakeWordOnly(words)) return
        say("The glasses did \"$words\" themselves")
        val turn = questions.claimTyped(l, interaction, words)
        if (turn != null) return turns.update(turn) { it.copy(problem = TurnProblem.OnGlasses) }
        turns.record(TurnRecord(interaction, System.currentTimeMillis(), words, problem = TurnProblem.OnGlasses))
    }

    /** ev341 ExternalTranscriptionRequest: a question typed or handwritten, on the Display or in the app; no audio comes. */
    private fun externalTranscription(l: Svc15Link, body: ByteArray) {
        if (!display()) return say(
            "${oxide.eventName(EV_EXTERNAL_TRANSCRIPTION_REQUEST)} ($EV_EXTERNAL_TRANSCRIPTION_REQUEST), ${body.size} bytes ${
                body.protoText()
            }"
        )
        if (l.m0 == null || l.s0 == null) return say("A question came before the assistant channels were up; dropped")
        val f = runCatching { thrift.loads(body) }.getOrNull()
            ?: return say("An unreadable transcription request, ${body.size} bytes ${body.hexHead()}")
        val interaction = f[1].asText()
        val words = f[2].asText().trim()
        if (interaction.isEmpty() || words.isEmpty() || !l.claimed.add(interaction)) return
        val turn = questions.claimTyped(l, interaction, words)
        if (turn == null) l.fresh.add(interaction)
        l.written.add(interaction)
        say("Read \"$words\" (${if (f[4] == true) "handwritten" else "typed"}${if (turn != null) " in the app" else ""})")
        val question = turn?.let { diary.turn(it)?.question } ?: words
        scope.launch { answering.answer(l, interaction, question, Visual.NONE, turn = turn ?: interaction) }
    }

    /** 1002 opens a segmented message, 1003 carries its pieces; the whole one goes on as its own type. */
    private suspend fun segment(l: Svc15Link, type: Int, blob: ByteArray) {
        if (type == MT_SEGMENTED_HEADER) {
            val header = SegmentedMessageHeader.parseFrom(blob)
            if (!l.segments.header(header.messageId, header.type, header.totalSize)) say("Segmented message ${header.messageId} opened twice")
            return
        }
        val piece = SegmentedMessageBuffer.parseFrom(blob)
        val id = piece.messageId
        when (val made = l.segments.piece(id, piece.buffer.toByteArray(), piece.eom)) {
            is Segments.Piece.Whole -> inner(l, made.type, made.bytes)
            is Segments.Piece.Truncated -> say("Segmented message $id came to ${made.got} bytes of ${made.size}")
            Segments.Piece.Unknown -> say("A segment of unknown message $id")
            Segments.Piece.More -> Unit
        }
    }

    /**
     * ev74 RemoteImageCaptureResponse {1 interactionId, 2 imageUuid, 3 requiresOcr, 4 qrCodes, 5 captureHandle}: the
     * glasses took the photo asked for, which comes next; with requiresOcr their OCR of it follows as ev65.
     */
    private fun imageCaptured(l: Svc15Link, body: ByteArray) {
        val f = runCatching { thrift.loads(body) }.getOrDefault(emptyMap())
        val interaction = f[1].asText()
        if (f[3] == true && interaction.isNotEmpty()) l.ocrComing.add(interaction)
        photos.captured(interaction, f[2].asText())
        say("The glasses took the photo: ${body.protoText()}")
    }

    /**
     * ev65 MmaiInteractionRequest {1 interactionId, 2 ocrResult, 3 ocrPatchUuids}: the text the glasses' own OCR read in
     * the photo for a visual question.
     */
    private fun mmaiRequest(l: Svc15Link, body: ByteArray) {
        val f = runCatching { thrift.loads(body) }.getOrNull()
            ?: return say("An unreadable MmaiInteractionRequest")
        val interaction = f[1].asText()
        photos.saw("ev65")
        val text = runCatching { GlassesOcr(thrift).read(f[2].asText()) }
            .getOrElse { return say("Unreadable OCR from the glasses (${it.message})") }
        say("The glasses read ${text.lines().size} lines of text in the photo")
        l.ocrOf(interaction).complete(text)
    }

    /** ev307: the live transcript, or what the glasses are about to say themselves. */
    private fun voiceState(body: ByteArray) {
        val f = runCatching { thrift.loads(body) }.getOrNull() ?: return
        val words =
            f.values.filterIsInstance<String>().firstOrNull { it.isNotBlank() && !it.isUuid() }
                ?: return
        say("Glasses: \"$words\"")
    }

    private suspend fun fulfillmentRequest(l: Svc15Link, body: ByteArray) {
        if (l.m0 == null || l.s0 == null) return say("A question came before the assistant channels were up; dropped")
        val m = runCatching { thrift.loads(body) }.getOrNull()
            ?: return say("An unreadable question, ${body.size} bytes ${body.hexHead()}")
        val interaction = l.partnerInteraction(m[1].asText())
        val partner = l.partnerSession(interaction) ?: l.currentPartner
        if (partner != null) {
            if (l.foreign || l.ended(partner) || interaction in l.closed || interaction !in l.partnerTurns) return
            if (!l.verified(partner)) {
                scope.launch { if (answering.awaitPartnerWake(l, interaction)) fulfillmentRequest(l, body) }
                return
            }
            if (session.link !== l || !l.partnerCanAnswer(interaction)) return
        }
        val transcript = m[2].asStruct()[1].asStruct()[1].asText()
        if (interaction.isEmpty() || !l.claimed.add(interaction)) return
        if (m[11] !in FOLLOW_UP_INVOCATIONS) l.fresh.add(interaction)
        // ev57 field 59, wakewordInfo {4 text}: the phrase that woke the glasses. Neither Hey Meta nor Hey Muse is the wearer's own.
        val woken = m[59].asStruct()[4].asText().trim()
        val phrase = store.config.value.phraseConfig
        if (woken.isNotEmpty() && phrase != null && !wake.isMetaOnly(
                woken.replace(
                    '_',
                    ' '
                )
            ) && !woken.contains("muse", ignoreCase = true)
        ) {
            l.byPhrase[interaction] = woken
            say("Woken by \"$woken\": the question goes to ${phrase.baseUrl}")
        }
        // In a session the request has its own id; the microphone's is the session's, and it is the same turn.
        if (interaction !in l.partnerTurns) {
            l.listening?.takeIf { it != interaction }?.let {
                l.sessionOf[interaction] = it
                l.claimed.add(it)
            }
        }
        m[8].asText().takeIf { it.isNotBlank() && !l.streamIds.containsKey(interaction) }
            ?.let { session.streamIfNone(l, interaction, it) }
        session.simplified(l, m[30] != false)
        val visual = Visual.from(m)
        say("Heard \"$transcript\" (request ${body.protoText()}, understanding ${m[2].describeRead()})")
        // The question typed in the app: no audio, and the model answers it whatever the glasses made of it.
        questions.claimTyped(l, interaction, transcript)?.let { turn ->
            say("The Display asked the question typed in the app")
            val question = diary.turn(turn)?.question ?: transcript
            scope.launch { answering.answer(l, interaction, question, visual, tools.toolbox(l, m), turn) }
            return
        }
        // The glasses' own understanding of the request, e.g. IN:REPLY_MESSAGE, and its slots: fields 23 and 26, or the
        // OnDeviceIntent {1 name, 4 slots} that Meta's schema puts in 55 and in understanding.nluResult, with 23 and 26 flags.
        val nlu = m[55].asStruct().ifEmpty { m[2].asStruct()[2].asStruct()[2].asStruct() }
        val intent = m[23].asText().ifEmpty { nlu[1].asText() }
        val slots = m[26] as? Map<*, *> ?: nlu[4]
        say("Understood $intent, slots ${slots.deepText()}")
        if (answering.wantAudio() && !actions.replyAwaited()) {
            if (intent == "IN:START_LIVE_AI" || (intent == "IN:WAKE_WORD" && interaction in l.closed)) {
                actions.doneWithoutModel(intent)
                return
            }
            val mic = l.listening ?: interaction
            val turnEars = l.earsOf[mic] ?: session.ears
            val ended = session.micEnded
            val followUp = m[11] in FOLLOW_UP_INVOCATIONS || l.foreign
            val glasses = tools.toolbox(l, m)
            if (l.foreign) session.ears?.finish()
            scope.launch {
                if (!followUp && ended != null) withTimeoutOrNull(AUDIO_TAIL_MS) { ended.await() }
                if (session.link !== l || interaction in l.closed) return@launch
                val audio = turnEars?.wav()
                if (audio != null) {
                    say("Sending ${audio.size / 1000} KB of audio to the model")
                    answering.answer(
                        l,
                        interaction,
                        "",
                        visual,
                        glasses,
                        audio = audio,
                        fallbackTranscript = transcript
                    )
                } else if (!l.foreign) {
                    say("No microphone audio came for $interaction; answering from transcript")
                    if (!actions.doneWithoutModel(intent)) actions.dispatch(
                        l,
                        interaction,
                        transcript,
                        intent,
                        slots,
                        visual,
                        body,
                        glasses
                    )
                } else {
                    say("No microphone audio came for $interaction")
                }
            }
            return
        }
        // The wearer speaks a language the glasses have no pack for: their words and their understanding of them are
        // not the wearer's. The phone's, in that language, answer instead; the glasses' only if the phone heard nothing.
        if (store.config.value.speechLanguage.isNotEmpty() && language.chosenLocale() == null) {
            val mic = l.listening ?: interaction
            scope.launch {
                // The whole stream as heard; if the recogniser is still at it, what it has heard so far.
                val own = (withTimeoutOrNull(OWN_WORDS_MS) {
                    l.heard.getOrPut(mic) { CompletableDeferred() }.await()
                }
                    ?: l.words[mic]?.joinToString(" "))?.trim()
                l.heard.remove(mic)
                l.words.remove(mic)
                if (own.isNullOrEmpty()) say("The phone heard nothing; answering the glasses' words") else say(
                    "Heard \"$own\" myself"
                )
                answering.answer(l, interaction, own?.takeIf { it.isNotEmpty() } ?: transcript, visual)
            }
            return
        }
        // A language the glasses do not hear: their words and their understanding of them are noise, the phone's stand.
        if (l.foreign) {
            val heard = l.recognitionDone
            val mic = l.listening ?: interaction
            val glasses = tools.toolbox(l, m)
            // The question has ended. In a follow-up the glasses keep the microphone open past it, and the phone's
            // recogniser gives its words only at the end of the audio, so it is told the end here.
            session.ears?.finish()
            scope.launch {
                withTimeoutOrNull(HEARD_WAIT_MS) { heard.await() }
                val text = l.words[mic]?.joinToString(" ")?.trim().orEmpty()
                val spoken = l.locale.getDisplayLanguage(Locale.ENGLISH)
                if (text.isEmpty() || wake.isWakeWordOnly(text)) {
                    say("Heard nothing in $spoken myself for $interaction")
                    return@launch answering.speakTurn(
                        l,
                        interaction,
                        "",
                        "Tell the wearer you did not catch the question."
                    )
                }
                say("Heard \"$text\" myself, in $spoken")
                actions.dispatch(l, interaction, text, "", null, visual, body, glasses)
            }
            return
        }
        if (actions.doneWithoutModel(intent)) return
        actions.dispatch(l, interaction, transcript, intent, slots, visual, body, tools.toolbox(l, m))
    }

    /** 5005: `<streamId>_<interactionId>_<pcmBytes>_<ms>`, the PCM bytes the glasses played. */
    private fun streamStatus(text: String) {
        val parts = text.split("_")
        if (parts.size < 4) return say("Stream status $text")
        val ms = parts.last().toLongOrNull() ?: return
        val pcm = parts[parts.size - 2].toLongOrNull() ?: return
        val interaction = parts.subList(1, parts.size - 2).joinToString("_")
        turns.update(
            session.link?.typedOf?.get(interaction) ?: interaction
        ) { it.copy(playedMs = pcm / PCM_BYTES_PER_MS) }
        if (pcm < (ms - PLAYED_SLACK_MS) * PCM_BYTES_PER_MS) say("The glasses played only ${pcm / PCM_BYTES_PER_MS} ms of $ms ms")
    }

    /** 1026 is either the bare locale string or `{1: locale}`. */
    private fun parseLocale(payload: ByteArray): Locale {
        val text =
            if (payload.size > 2 && payload[0] == 0x0a.toByte() && payload[1].toInt() == payload.size - 2) {
                payload.copyOfRange(2, payload.size).decodeToString()
            } else {
                payload.decodeToString()
            }
        return Locale.forLanguageTag(text.trim().replace('_', '-')).takeIf { it.language.isNotEmpty() }
            ?: Locale.US
    }

    /**
     * The named MMAI_ONFRAME_KILLSWITCH from a StartInteraction's server ASR context (18.41), not the bare top-level
     * 41: the two can disagree, and only the named one says whether the glasses mean to stop sending frames.
     */
    private fun namedKillswitch(fields: Map<Int, Any?>): Boolean? =
        ((fields[18].asStruct()[41] as? Map<*, *>)?.get("MMAI_ONFRAME_KILLSWITCH")) as? Boolean

    companion object {
        /**
         * Why the microphone [header] names audio the decoder cannot take, or null: it takes Opus in its framings, at
         * any of Opus' rates. A header that names none is Opus, as the glasses have always sent.
         */
        fun micRefusal(header: VoiceStreamHeader): String? {
            val encoding = header.audioEncoding
            if (header.hasAudioEncoding() && encoding !in OPUS) return "audio encoded as $encoding"
            val rate = header.audioSampleRate
            if (rate != 0 && rate !in OPUS_RATES) return "audio at $rate Hz"
            return null
        }

        private val OPUS = setOf(
            AudioStreamerSpec.AudioEncoding.OPUS,
            AudioStreamerSpec.AudioEncoding.OPUS_METADATA,
            AudioStreamerSpec.AudioEncoding.OPUS_4B_LE,
        )
        private val OPUS_RATES = setOf(8_000, 12_000, 16_000, 24_000, 48_000)

        // 5005 counts the PCM played at 96 bytes per millisecond.
        private const val PCM_BYTES_PER_MS = 96L

        // Played this much short of the whole still counts as played.
        private const val PLAYED_SLACK_MS = 10L

        // How long a question waits for the phone's own words in a speech language the glasses lack.
        private const val OWN_WORDS_MS = 4_000L

        // From the glasses' question to the phone's own words for it, in a language the glasses do not hear.
        private const val HEARD_WAIT_MS = 8_000L
        private const val SESSION_USE_CASE = 7L
        private const val LIVE_AI_USE_CASE = 3L
        private const val REMOTE_SUCCESS = 12L
        private const val SESSION_COMPLETED = 5L
        private const val SESSION_STOPPED = 6L
        private const val SESSION_STOPPING = 10L
        private val PARTNER_END_STATES = setOf(SESSION_COMPLETED, SESSION_STOPPED, SESSION_STOPPING)
        private const val AUDIO_TAIL_MS = 400L

        // ev57 field 11, invocationMethod: 1 for the wake word, 3 for the reply to an answer that asked something, 5 for
        // a question after any other answer.
        private val FOLLOW_UP_INVOCATIONS = setOf(3L, 5L)

        /** ev289's mode for a Live AI session. */
        private const val MODE_LIVE_AI = 2L
    }
}
