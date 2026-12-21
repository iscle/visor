package com.macedonga.visor.data.assistant.svc15

import com.macedonga.visor.data.assistant.DefaultAssistantRepository
import com.macedonga.visor.data.assistant.DefaultDiaryRepository
import com.macedonga.visor.data.assistant.EV_TTS_END_INFO
import com.macedonga.visor.data.assistant.EV_TTS_START_INFO
import com.macedonga.visor.data.assistant.EV_VOICE_ACTION_RESPONSE
import com.macedonga.visor.data.assistant.LivePlayout
import com.macedonga.visor.data.assistant.MT_NET_EVENT
import com.macedonga.visor.data.assistant.MT_STREAM_AUDIO
import com.macedonga.visor.data.assistant.MT_STREAM_END
import com.macedonga.visor.data.assistant.MT_STREAM_HEADER
import com.macedonga.visor.data.assistant.OpusPacket
import com.macedonga.visor.data.assistant.StreamingOpusEncoder
import com.macedonga.visor.data.assistant.Svc15Codec
import com.macedonga.visor.data.glasses.protocol.ThriftWriter
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.ToolAction
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.TurnSource
import com.macedonga.visor.domain.util.runSuspendCatching
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Streams a live model's PCM output onto s0 as real-time Opus frames, aborting on barge-in. */
internal class LiveAudioPlayout(
    private val session: Svc15Session,
    private val wire: Svc15Wire,
    private val turns: TurnBook,
    private val diary: DefaultDiaryRepository,
    /** Live AI's session now, or its interaction before the session has an id. */
    private val liveSession: () -> String,
    private val scope: CoroutineScope,
    private val say: (String) -> Unit,
) : LivePlayout {
    private val oxide = Svc15Codec()

    private val lock = Any()
    private var activeBurst: AudioBurst? = null

    // Every answer not finished yet: the newest waits for the one still playing out.
    private val unfinished = mutableListOf<AudioBurst>()
    private val openedTurns: MutableSet<String> = Collections.newSetFromMap(ConcurrentHashMap())

    override val isSpeaking: Boolean
        get() = synchronized(lock) { activeBurst?.done?.isCompleted == false }

    override fun note(text: String) = say(text)

    override fun recordTurn(
        turnId: String,
        startedAt: Long,
        question: String,
        answer: String,
        photo: ByteArray?,
        remembered: List<String>,
        actions: List<ToolAction>,
    ) {
        val existing = diary.turn(turnId)
        if (existing == null) {
            val live = liveSession()
            turns.record(
                TurnRecord(
                    interactionId = turnId,
                    at = startedAt,
                    question = question,
                    answer = answer,
                    modelMs = if (answer.isNotEmpty()) System.currentTimeMillis() - startedAt else 0,
                    source = TurnSource.LIVE_AI,
                    session = live,
                    conversation = "live-$live",
                    remembered = remembered,
                    actions = actions,
                ),
            )
            if (photo != null) turns.keepPhoto(turnId, photo)
        } else {
            turns.update(turnId) { prev ->
                prev.copy(
                    question = question.ifEmpty { prev.question },
                    answer = answer.ifEmpty { prev.answer },
                    modelMs = if (prev.modelMs == 0L && answer.isNotEmpty()) System.currentTimeMillis() - startedAt else prev.modelMs,
                    remembered = if (remembered.isNotEmpty()) remembered else prev.remembered,
                    actions = if (actions.isNotEmpty()) actions else prev.actions,
                )
            }
            if (photo != null && existing.image.isEmpty()) turns.keepPhoto(turnId, photo)
        }
    }

    override fun pushAudio(
        turnId: String,
        samples: ShortArray,
        rate: Int,
        question: String,
        answer: String
    ) {
        val burst = synchronized(lock) {
            val cur = activeBurst
            if (cur != null && !cur.closing && cur.turnId == turnId && !cur.interrupted) {
                if (question.isNotEmpty()) cur.question = question
                if (answer.isNotEmpty()) cur.answer = answer
                cur
            } else {
                cur?.let { prev ->
                    prev.closing = true
                    prev.chunks.close()
                }
                val sub = if (openedTurns.add(turnId)) turnId else UUID.randomUUID().toString()
                AudioBurst(sub, turnId, rate, question, answer, cur?.done).also {
                    activeBurst = it
                    unfinished += it
                    it.start()
                }
            }
        }
        burst.chunks.trySend(samples)
    }

    override fun finishAudio(turnId: String) {
        synchronized(lock) {
            val cur = activeBurst
            if (cur != null && cur.turnId == turnId) {
                cur.closing = true
                cur.chunks.close()
            }
        }
    }

    override suspend fun awaitAudioIdle() {
        val cur = synchronized(lock) { activeBurst } ?: return
        cur.closing = true
        cur.chunks.close()
        cur.done.await()
    }

    override fun interrupt() {
        val bursts = synchronized(lock) {
            activeBurst = null
            unfinished.toList()
        }
        for (burst in bursts) {
            burst.interrupted = true
            burst.closing = true
            burst.chunks.close()
            burst.job?.cancel()
        }
    }

    private inner class AudioBurst(
        val sub: String,
        val turnId: String,
        val rate: Int,
        @Volatile var question: String,
        @Volatile var answer: String,
        val previousDone: CompletableDeferred<Unit>?,
    ) {
        val chunks = Channel<ShortArray>(Channel.UNLIMITED)
        val done = CompletableDeferred<Unit>()
        @Volatile
        var closing = false
        @Volatile
        var interrupted = false
        var job: Job? = null

        fun start() {
            job = scope.launch {
                previousDone?.await()
                val encoder = runCatching { StreamingOpusEncoder(rate) }.getOrElse {
                    say("Live AI: no Opus encoder (${it.message})")
                    return@launch
                }
                val pendingPackets = ArrayDeque<OpusPacket>()
                var headerSent = false
                var openedLink: Svc15Link? = null
                var openedMono = 0L
                var startNs = 0L
                var dueUs = 0L
                var sentUs = 0L

                suspend fun emitBatch(batch: List<OpusPacket>): Boolean {
                    if (!headerSent) {
                        openedMono = System.nanoTime() / 1_000_000
                        val l = openSubStream(sub, question, answer, openedMono) ?: return false
                        openedLink = l
                        startNs = System.nanoTime()
                        headerSent = true
                        sendSubFrame(
                            l,
                            batch,
                            first = true,
                            sub = sub,
                            q = question,
                            a = answer
                        )
                    } else {
                        sendSubFrame(
                            openedLink ?: return false,
                            batch,
                            first = false,
                            sub = sub,
                            q = question,
                            a = answer
                        )
                    }
                    val dur = batch.sumOf { it.durationUs }
                    dueUs += dur
                    sentUs += dur
                    val wait = dueUs / 1000 - (System.nanoTime() - startNs) / 1_000_000
                    if (wait > 0 && !interrupted) delay(wait)
                    return true
                }

                try {
                    for (pcm in chunks) {
                        if (interrupted) break
                        encoder.encode(pcm).forEach(pendingPackets::addLast)
                        while (pendingPackets.size >= 2 && !interrupted) {
                            val pair = listOf(
                                pendingPackets.removeFirst(),
                                pendingPackets.removeFirst()
                            )
                            if (!emitBatch(pair)) break
                        }
                    }
                    if (!interrupted) {
                        encoder.finish().forEach(pendingPackets::addLast)
                        while (pendingPackets.isNotEmpty() && !interrupted) {
                            val batch = if (pendingPackets.size >= 2) {
                                listOf(
                                    pendingPackets.removeFirst(),
                                    pendingPackets.removeFirst()
                                )
                            } else {
                                listOf(pendingPackets.removeFirst())
                            }
                            if (!emitBatch(batch)) break
                        }
                    }
                } catch (_: CancellationException) {
                } catch (e: Exception) {
                    say("Live AI: audio stream failed: ${e.message}")
                } finally {
                    encoder.close()
                    val l = openedLink
                    if (headerSent && l != null) {
                        withContext(NonCancellable) {
                            runSuspendCatching { closeSubStream(l, sub, question, answer, openedMono, sentUs / 1000) }
                            turns.update(turnId) { it.copy(sentMs = it.sentMs + sentUs / 1000) }
                            session.show(l, AssistantPhase.LISTENING)
                            if (answer.isNotBlank()) say("Live AI answered${if (interrupted) " (interrupted)" else ""}: \"$answer\"")
                        }
                    }
                }
            }
            // However it ends, stopped while waiting too: a tool call may be waiting for it.
            job?.invokeOnCompletion {
                synchronized(lock) { unfinished -= this }
                done.complete(Unit)
            }
        }
    }

    private suspend fun openSubStream(sub: String, q: String, a: String, mono: Long): Svc15Link? {
        val l = session.link ?: return null
        val m0 = l.m0 ?: return null
        val s0 = l.s0 ?: return null
        wire.preamble(l, sub, q.ifEmpty { "…" }, a.ifEmpty { "…" })
        val e388 =
            ThriftWriter().i64(1, System.currentTimeMillis()).i64(2, mono).str(3, sub).done()
        l.mux.send(m0, oxide.netEvent(EV_TTS_START_INFO, e388), messageType = MT_NET_EVENT)
        delay(20)
        val streamId = l.streamIds[sub] ?: l.latestStream
        val header = DefaultAssistantRepository.streamHeader(streamId, sub)
        if (streamId.isEmpty()) say("Live AI: no stream id from the glasses; audio may not play")
        l.mux.send(s0, header, messageType = MT_STREAM_HEADER)
        session.show(l, AssistantPhase.SPEAKING)
        return l
    }

    private suspend fun sendSubFrame(
        l: Svc15Link,
        packets: List<OpusPacket>,
        first: Boolean,
        sub: String,
        q: String,
        a: String
    ) {
        val s0 = checkNotNull(l.s0)
        val m0 = checkNotNull(l.m0)
        val frame = packets.fold(ByteArray(0)) { acc, p ->
            acc + ByteBuffer.allocate(4).order(ByteOrder.LITTLE_ENDIAN).putInt(p.data.size)
                .array() + p.data
        }
        if (first) {
            l.mux.send(s0, frame, messageType = MT_STREAM_AUDIO)
            if (l.simplified) {
                wire.sendNetEvent(
                    l,
                    m0,
                    oxide.netEvent(
                        EV_VOICE_ACTION_RESPONSE,
                        oxide.varm(sub, q.ifEmpty { "…" }, a.ifEmpty { "…" })
                    )
                )
            }
        } else {
            // Bare header: tagged with type 0, only the first 40 ms would ever play.
            l.mux.send(s0, frame)
        }
    }

    /** The stream's end, the VARM if it has not gone, and ev389 with the [playedMs] sent. */
    private suspend fun closeSubStream(l: Svc15Link, sub: String, q: String, a: String, mono: Long, playedMs: Long) {
        val s0 = l.s0 ?: return
        val m0 = l.m0 ?: return
        l.mux.send(s0, ByteArray(0), messageType = MT_STREAM_END)
        if (!l.simplified) {
            wire.sendNetEvent(
                l,
                m0,
                oxide.netEvent(
                    EV_VOICE_ACTION_RESPONSE,
                    oxide.varm(sub, q.ifEmpty { "…" }, a.ifEmpty { "…" })
                )
            )
        }
        val e389 = wire.ttsEnd(sub, mono, playedMs)
        for (event in listOf(oxide.netEvent(EV_TTS_END_INFO, e389), wire.answerAlive(sub))) {
            l.mux.send(m0, event, messageType = MT_NET_EVENT)
            delay(20)
        }
    }
}
