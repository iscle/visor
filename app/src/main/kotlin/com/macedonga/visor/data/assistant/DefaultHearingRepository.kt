package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.meta.hearing.ActivationFailure
import com.macedonga.visor.data.proto.meta.hearing.AppState
import com.macedonga.visor.data.proto.meta.hearing.FitComplete
import com.macedonga.visor.data.proto.meta.hearing.Personalization.Environment
import com.macedonga.visor.data.proto.meta.hearing.PlayToneResponse
import com.macedonga.visor.data.proto.meta.hearing.hearingInputs
import com.macedonga.visor.data.proto.meta.hearing.hearingSideInput
import com.macedonga.visor.data.proto.meta.hearing.personalization
import com.macedonga.visor.data.proto.meta.hearing.playTone
import com.macedonga.visor.data.proto.meta.hearing.resumeHearing
import com.macedonga.visor.data.proto.meta.hearing.userSetting
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingAppState
import com.macedonga.visor.domain.model.assistant.HearingCause
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRefusal
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.Thresholds
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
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
class DefaultHearingRepository @Inject constructor(private val connection: DefaultGlassesRepository) : Responder,
    HearingRepository {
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
        when (message.info.messageType) {
            MT_APP_STATE -> {
                val app = runCatching { AppState.parseFrom(message.payload) }.getOrNull() ?: return
                val setting = app.userSetting
                val tone = app.personalization
                _state.update {
                    it.copy(
                        run = HearingAppState.of(app.valueValue.toLong()),
                        cause = HearingCause.of(app.causeValue.toLong()),
                        style = (if (setting.hasEnhancementPreset()) FocusStyle.entries.firstOrNull { st -> st.preset == setting.enhancementPresetValue } else null)
                            ?: it.style,
                        volume = if (setting.hasVolumeOffset()) setting.volumeOffset else it.volume,
                        refusal = if (app.valueValue == RUNNING) null else it.refusal,
                        mode = if (app.hasMode()) HearingMode.of(app.modeValue.toLong()) else it.mode,
                        fitted = if (app.hasHearingProfileStatus()) app.hearingProfileStatus.setupComplete else it.fitted,
                        correction = if (app.hasPersonalization()) CorrectionTone(
                            tone.volumeOffset,
                            tone.sharpnessOffset,
                            tone.balanceOffset,
                            tone.environment == Environment.ENVIRONMENT_NOISY
                        ) else it.correction,
                        at = System.currentTimeMillis(),
                    )
                }
                val s = _state.value
                note(
                    "${s.mode.name.lowercase()}: ${s.run.name.lowercase()}" + (if (app.hasCause()) " (${s.cause.name.lowercase()})" else "") +
                            (s.fitted?.let { if (it) ", fitted" else ", not fitted" } ?: ""),
                )
            }

            MT_ACTIVATION_FAILURE -> {
                val failure =
                    runCatching { ActivationFailure.parseFrom(message.payload) }.getOrNull()
                        ?: return
                val why = HearingRefusal.of(failure.reasonValue.toLong())
                _state.update {
                    it.copy(
                        refusal = why,
                        run = HearingAppState.OFF,
                        at = System.currentTimeMillis()
                    )
                }
                note("Start refused: ${why.name.lowercase()}")
            }

            MT_USER_SETTING_FAILURE -> note("Conversation focus did not take the style or volume")
            MT_PLAY_TONE_RESPONSE -> {
                val response =
                    runCatching { PlayToneResponse.parseFrom(message.payload) }.getOrNull()
                        ?: return
                val ok = response.success
                toneAnswer?.complete(ok)
                if (!ok) note("Tone not played (code ${response.responseCodeValue})")
            }

            MT_FIT_COMPLETE -> {
                val ok = (runCatching { FitComplete.parseFrom(message.payload) }.getOrNull()
                    ?: return).success
                fitAnswer?.complete(ok)
                note(if (ok) "Hearing correction profile made" else "Hearing correction profile failed")
            }

            MT_PERSONALIZATION_FAILURE -> note("Hearing correction did not take the sound")
            // Four a second while the hearing app runs.
            MT_NOISE_LEVEL -> Unit
            else -> note("message type ${message.info.messageType} not handled")
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        if (channel?.let { it.first === connection && it.second == channelId } == true) channel =
            null
    }

    override fun start(style: FocusStyle?) = startApp(HearingMode.FOCUS, style?.preset)

    override fun startCorrection(test: Boolean) =
        startApp(if (test) HearingMode.CORRECTION_SETUP else HearingMode.CORRECTION, null)

    private fun startApp(mode: HearingMode, preset: Int?) {
        val data = listOfNotNull(
            SnApp().data("requestedMode", mode.number.toInt()),
            SnApp().data("hearingTrigger", TRIGGER_PHONE),
            SnApp().data("hearingSessionId", UUID.randomUUID().toString()),
            preset?.let { SnApp().data("enhancementPreset", it) },
        )
        _state.update { it.copy(refusal = null) }
        connection.submit {
            it.sendOnService(
                SVC_STATUS,
                SnApp.MT_START_APP,
                SnApp().app(APP_HEARING, data)
            )
        }
        note("Starting ${mode.name.lowercase()}")
    }

    override fun stop() {
        connection.submit {
            it.sendOnService(
                SVC_STATUS,
                SnApp.MT_STOP_APP,
                SnApp().stop(APP_HEARING)
            )
        }
        note("Stopping the hearing app")
    }

    override suspend fun awaitRunning(mode: HearingMode, ms: Long): Boolean {
        val s =
            withTimeoutOrNull(ms) { state.first { (it.mode == mode && it.run == HearingAppState.ON) || it.refusal != null } }
        return s != null && s.refusal == null
    }

    override suspend fun awaitStopped(ms: Long) {
        withTimeoutOrNull(ms) { state.first { it.run == HearingAppState.OFF || it.run == HearingAppState.UNKNOWN } }
    }

    override suspend fun playTone(ear: Ear, hz: Int, dbHl: Int, on: Boolean): Boolean {
        val answer = CompletableDeferred<Boolean>()
        toneAnswer = answer
        sendHearing(
            MT_PLAY_TONE,
            playTone {
                this.side = ear.side.toInt()
                frequency = hz
                dbHL = dbHl.coerceIn(HearingState.MIN_DBHL, HearingState.MAX_DBHL)
                this.enabled = on
                requestId = Random.nextInt(1, Int.MAX_VALUE)
            }.toByteArray(),
        )
        return withTimeoutOrNull(ANSWER_MS) { answer.await() } ?: false
    }

    override suspend fun fit(left: Thresholds, right: Thresholds): Boolean {
        val answer = CompletableDeferred<Boolean>()
        fitAnswer = answer
        fun side(t: Thresholds) = hearingSideInput {
            dBHLFreq1000 = t.at1k.coerceIn(HearingState.MIN_DBHL, HearingState.MAX_DBHL)
            dBHLFreq2000 = t.at2k.coerceIn(HearingState.MIN_DBHL, HearingState.MAX_DBHL)
            dBHLFreq4000 = t.at4k.coerceIn(HearingState.MIN_DBHL, HearingState.MAX_DBHL)
        }
        sendHearing(MT_HEARING_INPUTS, hearingInputs {
            this.left = side(left)
            this.right = side(right)
            requestId = UUID.randomUUID().toString()
        }.toByteArray())
        note("Hearing test sent")
        return withTimeoutOrNull(FIT_MS) { answer.await() } ?: false
    }

    override fun tuneCorrection(tone: CorrectionTone) {
        val t = tone.copy(
            volume = tone.volume.coerceIn(HearingState.MIN_TONE, HearingState.MAX_TONE),
            sharpness = tone.sharpness.coerceIn(HearingState.MIN_TONE, HearingState.MAX_TONE),
            balance = tone.balance.coerceIn(HearingState.MIN_TONE, HearingState.MAX_TONE),
        )
        sendHearing(
            MT_PERSONALIZATION,
            // As the Meta app sends it: zeros left out, and a request id of its own.
            personalization {
                if (t.volume != 0) volumeOffset = t.volume
                if (t.sharpness != 0) sharpnessOffset = t.sharpness
                if (t.balance != 0) balanceOffset = t.balance
                environment =
                    if (t.noisy) Environment.ENVIRONMENT_NOISY else Environment.ENVIRONMENT_REGULAR
                requestId = nextRequestId()
            }.toByteArray(),
        )
        _state.update { it.copy(correction = t) }
    }

    override fun resume() = sendHearing(
        MT_RESUME,
        resumeHearing { requestId = UUID.randomUUID().toString() }.toByteArray()
    )

    /** The style and how much louder the voice is (-2 to 2): applied at once while it runs, kept for next time otherwise. */
    fun tune(style: FocusStyle, volume: Int) {
        val v = volume.coerceIn(HearingState.MIN_VOLUME, HearingState.MAX_VOLUME)
        sendHearing(
            MT_USER_SETTING,
            userSetting {
                this.volumeOffset = v
                version = "1"
                requestId = UUID.randomUUID().toString()
                enhancementPresetValue = style.preset
            }.toByteArray(),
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

    private val requests = AtomicInteger()

    /** The Meta app's: this run's random high half, and a count. */
    private fun nextRequestId(): Long = RUN_ID or requests.incrementAndGet().toLong()

    companion object {
        // The top bit always set, so every id is ten bytes on the wire.
        private val RUN_ID = Random.nextLong(1L shl 31, 1L shl 32) shl 32
        private const val ANSWER_MS = 5_000L
        private const val FIT_MS = 15_000L
        private const val RUNNING = 1
        private const val APP_HEARING = CompanionDeviceAppID.HEARING_VALUE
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
