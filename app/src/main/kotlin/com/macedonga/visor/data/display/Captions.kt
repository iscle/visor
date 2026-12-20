package com.macedonga.visor.data.display

import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.protocol.SVC_TRANSLATION
import com.macedonga.visor.data.proto.meta.smartglass.translation.SpeechSessionStatus
import com.macedonga.visor.data.proto.meta.smartglass.translation.TwoWayTranslation
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse
import com.macedonga.visor.domain.model.display.CaptionLine
import com.macedonga.visor.domain.model.display.CaptionsMode
import com.macedonga.visor.domain.model.display.CaptionsPhase
import com.macedonga.visor.domain.model.display.CaptionsState
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.display.CaptionsRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Display's live captions and translation, started as the Meta app starts them: svc28 StartApp (2000) for app 31,
 * TRANSLATION, with `action.lst_lc.action` and the two languages as intent data, closed with StopApp (2002) and the
 * matching stop action. The glasses recognise the speech themselves and send each turn back on svc72 as a
 * TwoWayTranslation; they say so when the wearer stops it there.
 */
@Singleton
class Captions @Inject constructor(private val connection: GlassesConnection) : CaptionsRepository {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val _state = MutableStateFlow(CaptionsState())
    override val state: StateFlow<CaptionsState> = _state.asStateFlow()
    private var wait: Job? = null

    init {
        scope.launch {
            connection.serviceData.collect { data ->
                when (data.serviceId) {
                    SVC_STATUS -> fromAppManager(data.messageType, data.payload)
                    SVC_TRANSLATION -> runCatching { fromSession(data.messageType, data.payload) }
                }
            }
        }
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().collect { up ->
                if (!up) _state.update { it.copy(phase = CaptionsPhase.IDLE) }
            }
        }
    }

    override fun start(mode: CaptionsMode, self: String, other: String) {
        if (connection.state.value.link != LinkState.READY) return
        val data = listOf(
            SnApp.data("action.lst_lc.self_lang", self), SnApp.data("action.lst_lc.other_lang", other),
            SnApp.data("action.lst_lc.request_id", UUID.randomUUID().toString()), SnApp.data("action.lst_lc.action", action(mode, "start")),
        )
        _state.value = _state.value.restart(CaptionsPhase.STARTING, mode)
        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, SnApp.app(APP_TRANSLATION, data)) }
        settleAfter { if (it.phase == CaptionsPhase.STARTING) it.copy(phase = CaptionsPhase.LIVE) else it }
    }

    override fun stop() {
        val now = _state.value
        if (now.phase == CaptionsPhase.IDLE) return
        _state.update { it.copy(phase = CaptionsPhase.STOPPING) }
        val data = listOf(SnApp.data("action.lst_lc.action", action(now.mode, "stop")), SnApp.data("action.lst_lc.request_id", UUID.randomUUID().toString()))
        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_STOP_APP, SnApp.stop(APP_TRANSLATION, data)) }
        settleAfter { if (it.phase == CaptionsPhase.STOPPING) it.copy(phase = CaptionsPhase.IDLE) else it }
    }

    // Other apps' starts and stops are answered here too; only the one being waited for counts.
    private fun fromAppManager(type: Int, payload: ByteArray) {
        val phase = _state.value.phase
        if (type == SnApp.MT_START_APP_RESPONSE && phase == CaptionsPhase.STARTING) {
            val code = runCatching { CompanionDeviceStartAppResponse.parseFrom(payload).errorCodeValue }.getOrDefault(0)
            wait?.cancel()
            _state.update {
                if (SnApp.started(code)) it.copy(phase = CaptionsPhase.LIVE)
                else it.copy(phase = CaptionsPhase.IDLE, refusal = code)
            }
        } else if (type == SnApp.MT_STOP_APP_RESPONSE && phase == CaptionsPhase.STOPPING) {
            wait?.cancel()
            _state.update { it.copy(phase = CaptionsPhase.IDLE) }
        }
    }

    private fun fromSession(type: Int, payload: ByteArray) {
        when (type) {
            MT_TWO_WAY_TRANSLATION -> turn(TwoWayTranslation.parseFrom(payload), _state.value.mode)?.let { line ->
                _state.update { now ->
                    val at = now.lines.indexOfLast { it.id == line.id }
                    val lines = if (at >= 0) now.lines.toMutableList().also { it[at] = line.copy(time = now.lines[at].time) } else (now.lines + line).takeLast(MAX_LINES)
                    now.copy(phase = if (now.phase == CaptionsPhase.IDLE) CaptionsPhase.LIVE else now.phase, lines = lines)
                }
            }
            // Also how a session the wearer started on the glasses shows here. Its category is 1 for captions as well.
            MT_INVITE_TO_JOIN -> _state.update {
                if (it.phase == CaptionsPhase.IDLE) it.restart(CaptionsPhase.LIVE) else it.copy(phase = CaptionsPhase.LIVE)
            }
            MT_SESSION_STATUS -> if (SpeechSessionStatus.parseFrom(payload).statusValue == STATUS_IDLE) ended()
            MT_END_FROM_FRAME, MT_STOPPING_FROM_FRAME -> ended()
        }
    }

    // A start makes the glasses end the session before it first; that end is not this one's.
    private fun ended() {
        if (_state.value.phase == CaptionsPhase.STARTING) return
        wait?.cancel()
        _state.update { it.copy(phase = CaptionsPhase.IDLE) }
    }

    private fun turn(t: TwoWayTranslation, mode: CaptionsMode): CaptionLine? {
        fun shown(done: String, partial: String) = (done + partial.takeUnless { it.trim() == PENDING }.orEmpty()).trim()
        val heard = (t.sourceFinalizedText + t.sourcePartialText).trim()
        val shown = shown(t.translatedFinalizedText, t.translatedPartialText).ifEmpty { shown(t.finalizedSpeech, t.partialSpeech) }.ifEmpty { t.text.trim() }
        // As the glasses show it; what was heard stands in until their text comes.
        val text = shown.ifEmpty { if (mode == CaptionsMode.CAPTIONS) heard else PENDING }
        if (text.isEmpty() || text == PENDING && heard.isEmpty()) return null
        val id = t.speechId.ifEmpty { "t${t.timestampMs}" }
        val done = t.speechTurnFinalized || t.sourcePartialText.isEmpty() && t.translatedPartialText.isEmpty() && t.partialSpeech.isEmpty()
        return CaptionLine(id, text, heard.takeIf { mode == CaptionsMode.TRANSLATION && it.isNotEmpty() && it != text }, done, System.currentTimeMillis())
    }

    private fun settleAfter(change: (CaptionsState) -> CaptionsState) {
        wait?.cancel()
        wait = scope.launch {
            delay(ANSWER_MS)
            _state.update(change)
        }
    }

    private fun action(mode: CaptionsMode, verb: String) =
        if (mode == CaptionsMode.TRANSLATION) "action.speech_translation.$verb" else "action.speech_caption.$verb"

    private companion object {
        const val MT_TWO_WAY_TRANSLATION = 1
        const val MT_INVITE_TO_JOIN = 2
        const val MT_END_FROM_FRAME = 4
        const val MT_SESSION_STATUS = 17
        const val MT_STOPPING_FROM_FRAME = 24
        const val STATUS_IDLE = 0
        const val APP_TRANSLATION = CompanionDeviceAppID.TRANSLATION_VALUE
        const val MAX_LINES = 300
        const val PENDING = "..."
        const val ANSWER_MS = 7_000L
    }
}
