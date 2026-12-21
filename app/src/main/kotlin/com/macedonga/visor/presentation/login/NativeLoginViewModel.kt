package com.macedonga.visor.presentation.login

import android.os.Build
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.login.bloks.BloksHost
import com.macedonga.visor.domain.login.bloks.BloksSession
import com.macedonga.visor.domain.model.account.AuthorizeRequest
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** What the native login shows: Meta's screen, what it asked of the window, a date it asked for, and its end. */
data class NativeLoginUiState(
    val screen: BloksSession.State?,
    /** No screenshots. */
    val secure: Boolean,
    val keepOn: Boolean,
    val dateAsk: NativeLoginViewModel.DateAsk?,
    val finished: Boolean,
)

@HiltViewModel
class NativeLoginViewModel @Inject constructor(
    val login: LoginRepository,
    private val phone: ThisPhoneRepository
) : ViewModel() {
    private var session: BloksSession? = null
    private var startedFor: AuthorizeRequest? = null
    private val _state = MutableStateFlow<BloksSession.State?>(null)

    /** What a screen asked of the window (no screenshots, screen kept on) and a date it asked for. */
    private val _secure = MutableStateFlow(false)
    private val _keepOn = MutableStateFlow(false)
    private val _dateAsk = MutableStateFlow<DateAsk?>(null)

    /** The login ended: state, not a callback, so a screen made again after rotation still hears it. */
    private val _finished = MutableStateFlow(false)

    val state: StateFlow<NativeLoginUiState> = uiState(_state, _secure, _keepOn, _dateAsk, _finished) {
        NativeLoginUiState(_state.value, _secure.value, _keepOn.value, _dateAsk.value, _finished.value)
    }

    data class DateAsk(val initialSeconds: Long?)

    // Where the asked date goes: Meta's screen, which waits for it.
    private var dateDone: ((Long?) -> Unit)? = null

    private val host = object : BloksHost {
        override fun openUrl(url: String) = phone.openTab(url)

        override fun haptic() = phone.click()

        override fun shareText(text: String) = phone.share(text)

        override fun dial(number: String) = phone.dial(number)

        override fun copy(text: String) = phone.copy(text)

        override fun secure(on: Boolean) {
            _secure.value = on
        }

        override fun keepScreenOn(on: Boolean) {
            _keepOn.value = on
        }

        override fun pickDate(initialSeconds: Long?, withTime: Boolean, done: (Long?) -> Unit) {
            dateDone = done
            _dateAsk.value = DateAsk(initialSeconds)
        }

        override val apiLevel: Int get() = Build.VERSION.SDK_INT
        override val fontScale: Float get() = phone.fontScale
        override val densityDpi: Int get() = phone.densityDpi
        override val screenReader: Boolean get() = phone.screenReader
        override val reduceMotion: Boolean get() = phone.reduceMotion
    }

    /** Starts once per login request; the session outlives recomposition and rotation with this model. */
    fun start(): BloksSession? {
        val request = login.pending ?: return null
        session?.takeIf { startedFor === request }?.let { return it }
        session?.close()
        startedFor = request
        _state.value = null
        _secure.value = false
        _keepOn.value = false
        _dateAsk.value = null
        dateDone = null
        _finished.value = false
        return login.nativeSession(darkMode = true, host = host).also { s ->
            session = s
            s.onState = { _state.value = it }
            s.onOutcome = { outcome ->
                login.finishNative(outcome)
                _finished.value = true
            }
            s.start(request.url)
        }
    }

    /** The person answered the date with [seconds], or left it with null. */
    fun answerDate(seconds: Long?) {
        val done = dateDone
        dateDone = null
        _dateAsk.value = null
        done?.invoke(seconds)
    }

    override fun onCleared() {
        session?.close()
    }
}
