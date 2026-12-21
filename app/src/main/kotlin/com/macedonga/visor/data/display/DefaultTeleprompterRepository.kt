package com.macedonga.visor.data.display

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.protocol.SVC_TRANSLATION
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.model.display.PrompterPhase
import com.macedonga.visor.domain.model.display.PrompterState
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.display.TeleprompterRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Display's teleprompter, run from the phone as the Meta app runs it: svc28 StartApp (2000) for app 35 with the
 * script and its look as intent data, answered by 2001; a start while it shows replaces the text. StopApp (2002)
 * closes it, answered by 2003. Following the voice is the glasses' own `asr_enabled`, which the Meta app never sends.
 * The glasses do not say when the wearer closes it there; captions opening is seen, on svc72.
 */
@Singleton
class DefaultTeleprompterRepository @Inject constructor(private val connection: DefaultGlassesRepository, scopes: CoroutineScopes, private val snApp: SnApp) : TeleprompterRepository {
    private val scope = scopes.default("Teleprompter")
    private val _state = MutableStateFlow(PrompterState())
    override val state: StateFlow<PrompterState> = _state.asStateFlow()
    private var wait: Job? = null

    init {
        scope.launch {
            connection.serviceData.collect { data ->
                // DefaultCaptionsRepository or translation opening on the glasses takes the screen from it.
                if (data.serviceId == SVC_TRANSLATION && data.messageType == MT_INVITE_TO_JOIN && _state.value.phase == PrompterPhase.SHOWING) {
                    wait?.cancel()
                    _state.value = PrompterState()
                }
                if (data.serviceId != SVC_STATUS) return@collect
                when (data.messageType) {
                    // Other apps' starts are answered here too; only the one being waited for counts.
                    SnApp.MT_START_APP_RESPONSE -> if (_state.value.phase == PrompterPhase.STARTING) {
                        val code = runCatching { CompanionDeviceStartAppResponse.parseFrom(data.payload).errorCodeValue }.getOrDefault(0)
                        wait?.cancel()
                        _state.update {
                            if (snApp.started(code)) it.copy(phase = PrompterPhase.SHOWING, refusal = null)
                            else PrompterState(refusal = code)
                        }
                    }
                    SnApp.MT_STOP_APP_RESPONSE -> if (_state.value.phase == PrompterPhase.CLOSING) {
                        wait?.cancel()
                        _state.value = PrompterState()
                    }
                }
            }
        }
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().collect { up -> if (!up) _state.value = PrompterState() }
        }
    }

    override fun show(text: String, look: PrompterLook) {
        if (connection.state.value.link != LinkState.READY) return
        val data = listOfNotNull(
            snApp.data("text", text), snApp.data("layout_type", if (look.paged) LAYOUT_PAGED else LAYOUT_SCROLL),
            snApp.data("text_size_sp", look.sizeSp), snApp.data("scroll_speed", look.speed),
            snApp.data("session_id", UUID.randomUUID().toString()), snApp.data("app_type", APP_TYPE_NATIVE),
            if (look.followVoice) snApp.data("asr_enabled", 1) else null,
        )
        _state.update { it.copy(phase = PrompterPhase.STARTING, refusal = null, shown = text, look = look) }
        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, snApp.app(APP_TELEPROMPTER, data)) }
        // No answer: the start went out, and the glasses may still be drawing it.
        settleAfter { if (it.phase == PrompterPhase.STARTING) it.copy(phase = PrompterPhase.SHOWING) else it }
    }

    override fun close() {
        if (_state.value.phase == PrompterPhase.IDLE) return
        _state.update { it.copy(phase = PrompterPhase.CLOSING) }
        connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_STOP_APP, snApp.stop(APP_TELEPROMPTER)) }
        settleAfter { if (it.phase == PrompterPhase.CLOSING) PrompterState() else it }
    }

    private fun settleAfter(change: (PrompterState) -> PrompterState) {
        wait?.cancel()
        wait = scope.launch {
            delay(ANSWER_MS)
            _state.update(change)
        }
    }

    private companion object {
        const val MT_INVITE_TO_JOIN = 2
        const val APP_TELEPROMPTER = CompanionDeviceAppID.TELEPROMPTER_VALUE
        const val LAYOUT_SCROLL = 0
        const val LAYOUT_PAGED = 1
        const val APP_TYPE_NATIVE = 0
        const val ANSWER_MS = 7_000L
    }
}
