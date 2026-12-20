package com.macedonga.visor.data.media

import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionControlFromDevice
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionControlFromDevice.Experience
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionControlFromDevice.SessionState
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionControlFromMWA
import com.macedonga.visor.data.proto.oculus.autocapture.AutoCaptureSessionStateResponse
import com.macedonga.visor.data.proto.oculus.autocapture.autoCaptureSessionControlFromMWA
import com.macedonga.visor.data.proto.oculus.snappmanager.SNIntentResp
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.AutoCaptureMode
import com.macedonga.visor.domain.model.media.AutoCapturePhase
import com.macedonga.visor.domain.model.media.AutoCaptureProblem
import com.macedonga.visor.domain.model.media.AutoCaptureState
import com.macedonga.visor.domain.repository.media.AutoCaptureRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Autocapture: the glasses take photos and clips by themselves for a while. The phone starts, pauses, resumes and
 * stops it with the app manager's SNIntent `action.autocapture.*` on svc28, as Meta's app does, and the glasses say
 * yes or no in its answer (2301). On svc1998 the glasses tell the phone of the sessions it would run itself, a watch
 * workout's or Live AI's; Visor runs neither and says so, and asks there for the state the glasses keep.
 */
@Singleton
class AutoCapture @Inject constructor(private val connection: GlassesConnection) : Responder, AutoCaptureRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    // One intent at a time: the answer that comes next is its own.
    private val asking = Mutex()

    private val _state = MutableStateFlow(AutoCaptureState())
    override val state: StateFlow<AutoCaptureState> = _state.asStateFlow()

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 16)
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    override fun start(mode: AutoCaptureMode) = ask(START, mode) { it.copy(phase = AutoCapturePhase.ON, mode = mode) }

    override fun stop() = ask(STOP, null) { it.copy(phase = AutoCapturePhase.OFF, mode = null) }

    override fun pause(paused: Boolean) =
        if (paused) ask(PAUSE, null) { it.copy(phase = AutoCapturePhase.PAUSED) }
        else ask(RESUME, _state.value.mode) { it.copy(phase = AutoCapturePhase.ON) }

    private fun ask(action: String, mode: AutoCaptureMode?, then: (AutoCaptureState) -> AutoCaptureState) {
        if (connection.state.value.link != LinkState.READY) return _state.update { it.copy(problem = AutoCaptureProblem.NOT_CONNECTED) }
        scope.launch {
            asking.withLock {
                _state.update { it.copy(busy = true, problem = null, refusal = null) }
                val data = listOfNotNull(SnApp.data("trigger", "mwa_request"), mode?.let { SnApp.data("sessionMode", it.wire) })
                val answer = withTimeoutOrNull(ANSWER_MS) {
                    coroutineScope {
                        // Listening before it goes, so a quick answer is not missed.
                        val heard = async(start = CoroutineStart.UNDISPATCHED) {
                            connection.serviceData.first { it.serviceId == SVC_STATUS && it.messageType == MT_SNINTENT_RESPONSE }
                        }
                        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_SNINTENT, SnApp.intent(action, data)) }
                        heard.await()
                    }
                }?.let { runCatching { SNIntentResp.parseFrom(it.payload) }.getOrNull() }
                when {
                    answer == null -> _state.update { it.copy(busy = false, problem = AutoCaptureProblem.NO_ANSWER) }
                    answer.code == SNIntentResp.SNIntentStatus.SUCCESS -> _state.update { then(it).copy(busy = false) }
                    else -> {
                        val why = answer.failureReason.errorCodeValue.takeIf { it > 0 }?.let(SnApp::words) ?: answer.message.toStringUtf8().ifBlank { "refused" }
                        note("$action refused: $why")
                        _state.update { it.copy(busy = false, problem = AutoCaptureProblem.REFUSED, refusal = why) }
                    }
                }
            }
        }
    }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val reply = DataXConnection.mirror(message.info.channelId)
        when (message.info.messageType) {
            MT_FROM_DEVICE -> {
                val control = runCatching { AutoCaptureSessionControlFromDevice.parseFrom(message.payload) }.getOrNull() ?: return
                if (message.payload.isEmpty()) {
                    // The glasses' hello: ask what they are doing.
                    connection.send(reply, autoCaptureSessionControlFromMWA { sessionState = AutoCaptureSessionControlFromMWA.SessionState.AUTO_CAPTURE_SESSION_MWA_STATE_QUERY }.toByteArray(), messageType = MT_FROM_MWA)
                    return
                }
                note("glasses: ${control.sessionState} ${control.experience}")
                if (control.sessionState == SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_START) refuse(control, reply, connection)
                else seen(control.sessionState)
            }
            MT_STATE -> {
                val s = runCatching { AutoCaptureSessionStateResponse.parseFrom(message.payload) }.getOrNull() ?: return
                note("glasses' state: ${s.overallState}")
                seen(s.overallState)
            }
            else -> note("svc1998 type ${message.info.messageType}, ${message.payload.size} bytes")
        }
    }

    /** A session the phone would run: a workout needs the watch Meta's app reads, Live AI Meta's servers. */
    private suspend fun refuse(control: AutoCaptureSessionControlFromDevice, reply: Int, connection: DataXConnection) {
        val result = if (control.experience == Experience.AUTO_CAPTURE_SESSION_EXPERIENCE_ACTIVITY) AutoCaptureSessionControlFromMWA.Result.AUTO_CAPTURE_SESSION_CONTROL_RESULT_ERROR_SMART_WATCH_UNAVAILABLE
            else AutoCaptureSessionControlFromMWA.Result.AUTO_CAPTURE_SESSION_CONTROL_RESULT_ERROR_CONNECTION_UNAVAILABLE
        connection.send(reply, autoCaptureSessionControlFromMWA {
            sessionState = AutoCaptureSessionControlFromMWA.SessionState.AUTO_CAPTURE_SESSION_MWA_STATE_START
            this.result = result
            experience = control.experience
            if (control.hasMetadata()) metadata = control.metadata
        }.toByteArray(), messageType = MT_FROM_MWA)
    }

    // What the glasses say they do now; the mode stays what the phone asked for.
    private fun seen(s: SessionState) {
        val phase = when (s) {
            SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_STARTED, SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_RESUME -> AutoCapturePhase.ON
            SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_PAUSE -> AutoCapturePhase.PAUSED
            SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_STOPPED, SessionState.AUTO_CAPTURE_SESSION_DEVICE_STATE_STOP -> AutoCapturePhase.OFF
            else -> return
        }
        _state.update { it.copy(phase = phase, mode = it.mode.takeIf { phase != AutoCapturePhase.OFF }) }
    }

    private fun note(text: String) {
        _notes.tryEmit(text)
    }

    companion object {
        const val SVC = 1998
        const val MT_FROM_DEVICE = 4
        const val MT_FROM_MWA = 5
        const val MT_STATE = 7
        const val MT_SNINTENT_RESPONSE = 2301
        const val START = "action.autocapture.start"
        const val STOP = "action.autocapture.stop"
        const val PAUSE = "action.autocapture.pause"
        const val RESUME = "action.autocapture.resume"
        private const val ANSWER_MS = 10_000L
    }
}
