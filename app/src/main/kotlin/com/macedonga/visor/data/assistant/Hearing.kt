package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingCause
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRange
import com.macedonga.visor.domain.model.assistant.HearingRefusal
import com.macedonga.visor.domain.model.assistant.HearingRun
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.Thresholds
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.util.Wire
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.random.Random
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withTimeoutOrNull

/** The glasses' hearing service: conversation focus and hearing correction report their state here and take their sound. */
const val SVC_HEARING = 31337

/**
 * Conversation focus and hearing correction run from the phone, as the Meta app runs them. Starting and stopping go to
 * the app manager on svc28 (StartApp 2000 and StopApp 2002 for app 22, HEARING, with the mode and a session id as
 * intent data); focus's style and volume are a UserSetting (type 15) on the hearing service, correction's sound a
 * Personalization (type 4). The service reports its AppState (type 1) and why a start was refused (type 7). The hearing
 * test plays the tones the phone asks for (PlayTone 2, answered 17) and fits from the thresholds (HearingInputs 5,
 * FitComplete 6).
 */
@Singleton
class Hearing @Inject constructor(private val connection: GlassesConnection) : Responder, HearingRepository {
    private val _state = MutableStateFlow(HearingState())
    override val state: StateFlow<HearingState> = _state.asStateFlow()

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    // The hearing channel the glasses opened and its link, answered on its mirror; until then Visor opens its own.
    @Volatile
    private var channel: Pair<DataXConnection, Int>? = null

    // The one tone or fit the phone is waiting on: the Meta app asks for one at a time.
    @Volatile
    private var toneAnswer: CompletableDeferred<Boolean>? = null

    @Volatile
    private var fitAnswer: CompletableDeferred<Boolean>? = null

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        channel = connection to message.info.channelId
        val f = runCatching { Wire.parse(message.payload) }.getOrNull() ?: return
        when (message.info.messageType) {
            MT_APP_STATE -> {
                val setting = if (f.has(5)) Wire.parse(f.bytes(5)) else null
                val tone = if (f.has(4)) Wire.parse(f.bytes(4)) else null
                val profile = if (f.has(8)) Wire.parse(f.bytes(8)) else null
                _state.update {
                    it.copy(
                        run = HearingRun.of(f.varint(1)),
                        cause = HearingCause.of(f.varint(2)),
                        style = setting?.takeIf { s -> s.has(13) }?.let { s -> FocusStyle.entries.firstOrNull { st -> st.preset.toLong() == s.varint(13) } } ?: it.style,
                        volume = setting?.takeIf { s -> s.has(2) }?.varint(2)?.toInt() ?: it.volume,
                        refusal = if (f.varint(1) == 1L) null else it.refusal,
                        mode = if (f.has(3)) HearingMode.of(f.varint(3)) else it.mode,
                        fitted = profile?.let { p -> p.varint(1) == 1L } ?: it.fitted,
                        correction = tone?.let { t ->
                            CorrectionTone(t.varint(1).toInt(), t.varint(2).toInt(), t.varint(3).toInt(), t.varint(4) == ENVIRONMENT_NOISY)
                        } ?: it.correction,
                        at = System.currentTimeMillis(),
                    )
                }
                val s = _state.value
                note(
                    "${s.mode.name.lowercase()}: ${s.run.name.lowercase()}" + (if (f.has(2)) " (${s.cause.name.lowercase()})" else "") +
                        (s.fitted?.let { if (it) ", fitted" else ", not fitted" } ?: ""),
                )
            }
            MT_ACTIVATION_FAILURE -> {
                val why = HearingRefusal.of(f.varint(1))
                _state.update { it.copy(refusal = why, run = HearingRun.OFF, at = System.currentTimeMillis()) }
                note("Start refused: ${why.name.lowercase()}")
            }
            MT_USER_SETTING_FAILURE -> note("Conversation focus did not take the style or volume")
            MT_PLAY_TONE_RESPONSE -> {
                val ok = f.varint(3) == 1L
                toneAnswer?.complete(ok)
                if (!ok) note("Tone not played (code ${f.varint(2)})")
            }
            MT_FIT_COMPLETE -> {
                val ok = f.varint(1) == 1L
                fitAnswer?.complete(ok)
                note(if (ok) "Hearing correction profile made" else "Hearing correction profile failed")
            }
            MT_PERSONALIZATION_FAILURE -> note("Hearing correction did not take the sound")
            // EstimatedNoiseLevel {1 float, 2 timestamp}, four a second while the hearing app runs.
            MT_NOISE_LEVEL -> Unit
            else -> note("message type ${message.info.messageType} not handled")
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        if (channel?.let { it.first === connection && it.second == channelId } == true) channel = null
    }

    override fun start(style: FocusStyle?) = startApp(HearingMode.FOCUS, style?.preset)

    override fun startCorrection(test: Boolean) = startApp(if (test) HearingMode.CORRECTION_SETUP else HearingMode.CORRECTION, null)

    private fun startApp(mode: HearingMode, preset: Int?) {
        val data = listOfNotNull(
            SnApp.data("requestedMode", mode.number.toInt()), SnApp.data("hearingTrigger", TRIGGER_PHONE),
            SnApp.data("hearingSessionId", UUID.randomUUID().toString()),
            preset?.let { SnApp.data("enhancementPreset", it) },
        )
        _state.update { it.copy(refusal = null) }
        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, SnApp.app(APP_HEARING, data)) }
        note("Starting ${mode.name.lowercase()}")
    }

    override fun stop() {
        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_STOP_APP, SnApp.app(APP_HEARING)) }
        note("Stopping the hearing app")
    }

    override suspend fun awaitRunning(mode: HearingMode, ms: Long): Boolean {
        val s = withTimeoutOrNull(ms) { state.first { (it.mode == mode && it.run == HearingRun.ON) || it.refusal != null } }
        return s != null && s.refusal == null
    }

    override suspend fun awaitStopped(ms: Long) {
        withTimeoutOrNull(ms) { state.first { it.run == HearingRun.OFF || it.run == HearingRun.UNKNOWN } }
    }

    override suspend fun playTone(ear: Ear, hz: Int, dbHl: Int, on: Boolean): Boolean {
        val answer = CompletableDeferred<Boolean>()
        toneAnswer = answer
        sendHearing(
            MT_PLAY_TONE,
            Wire.message {
                varint(1, ear.side)
                varint(2, hz.toLong())
                varint(3, dbHl.coerceIn(HearingRange.MIN_DBHL, HearingRange.MAX_DBHL).toLong())
                flag(4, on)
                varint(5, Random.nextInt(1, Int.MAX_VALUE).toLong())
            },
        )
        return withTimeoutOrNull(ANSWER_MS) { answer.await() } ?: false
    }

    override suspend fun fit(left: Thresholds, right: Thresholds): Boolean {
        val answer = CompletableDeferred<Boolean>()
        fitAnswer = answer
        fun side(t: Thresholds) = Wire.message {
            listOf(t.at1k, t.at2k, t.at4k).forEachIndexed { i, v -> varint(i + 1, v.coerceIn(HearingRange.MIN_DBHL, HearingRange.MAX_DBHL).toLong()) }
        }
        sendHearing(MT_HEARING_INPUTS, Wire.message {
            bytes(1, side(left))
            bytes(2, side(right))
            string(3, UUID.randomUUID().toString())
        })
        note("Hearing test sent")
        return withTimeoutOrNull(FIT_MS) { answer.await() } ?: false
    }

    override fun tuneCorrection(tone: CorrectionTone) {
        val t = tone.copy(
            volume = tone.volume.coerceIn(HearingRange.MIN_TONE, HearingRange.MAX_TONE),
            sharpness = tone.sharpness.coerceIn(HearingRange.MIN_TONE, HearingRange.MAX_TONE),
            balance = tone.balance.coerceIn(HearingRange.MIN_TONE, HearingRange.MAX_TONE),
        )
        sendHearing(
            MT_PERSONALIZATION,
            Wire.message {
                varintUnsigned(1, t.volume.toLong())
                varintUnsigned(2, t.sharpness.toLong())
                varintUnsigned(3, t.balance.toLong())
                varint(4, if (t.noisy) ENVIRONMENT_NOISY else ENVIRONMENT_REGULAR)
            },
        )
        _state.update { it.copy(correction = t) }
    }

    override fun resume() = sendHearing(MT_RESUME, Wire.message { string(1, UUID.randomUUID().toString()) })

    /** The style and how much louder the voice is (-2 to 2): applied at once while it runs, kept for next time otherwise. */
    fun tune(style: FocusStyle, volume: Int) {
        val v = volume.coerceIn(HearingRange.MIN_VOLUME, HearingRange.MAX_VOLUME)
        sendHearing(
            MT_USER_SETTING,
            Wire.message {
                varintUnsigned(2, v.toLong())
                string(10, "1")
                string(11, UUID.randomUUID().toString())
                varint(13, style.preset.toLong())
            },
        )
        _state.update { it.copy(style = style, volume = v) }
    }

    private fun sendHearing(type: Int, payload: ByteArray) {
        connection.submit { mux ->
            val open = channel?.takeIf { it.first === mux }?.second
            if (open != null) mux.send(DataXConnection.mirror(open), payload, messageType = type)
            else mux.sendOnService(SVC_HEARING, type, payload)
        }
    }

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    companion object {
        private const val ANSWER_MS = 5_000L
        private const val FIT_MS = 15_000L
        private const val ENVIRONMENT_REGULAR = 1L
        private const val ENVIRONMENT_NOISY = 2L
        private const val APP_HEARING = 22L
        private const val TRIGGER_PHONE = 9
        private const val MT_APP_STATE = 1
        private const val MT_PLAY_TONE = 2
        private const val MT_PERSONALIZATION = 4
        private const val MT_HEARING_INPUTS = 5
        private const val MT_FIT_COMPLETE = 6
        private const val MT_ACTIVATION_FAILURE = 7
        private const val MT_NOISE_LEVEL = 8
        private const val MT_USER_SETTING = 15
        private const val MT_PLAY_TONE_RESPONSE = 17
        private const val MT_USER_SETTING_FAILURE = 18
        private const val MT_RESUME = 20
        private const val MT_PERSONALIZATION_FAILURE = 22
    }
}
