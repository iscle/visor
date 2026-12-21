package com.macedonga.visor.presentation.login

import android.os.Build
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.login.bloks.BloksHost
import com.macedonga.visor.domain.login.bloks.BloksSession
import com.macedonga.visor.domain.model.account.AuthorizeRequest
import com.macedonga.visor.domain.repository.account.LoginRepository
import com.macedonga.visor.domain.repository.settings.ThisPhoneRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import javax.inject.Inject

@HiltViewModel
class NativeLoginViewModel @Inject constructor(
    val login: LoginRepository,
    private val phone: ThisPhoneRepository
) : ViewModel() {
    private var session: BloksSession? = null
    private var startedFor: AuthorizeRequest? = null
    private val _state = MutableStateFlow<BloksSession.State?>(null)
    val state: StateFlow<BloksSession.State?> = _state.asStateFlow()

    /** What a screen asked of the window (no screenshots, screen kept on) and a date it asked for. */
    private val _secure = MutableStateFlow(false)
    val secure: StateFlow<Boolean> = _secure.asStateFlow()
    private val _keepOn = MutableStateFlow(false)
    val keepOn: StateFlow<Boolean> = _keepOn.asStateFlow()
    private val _dateAsk = MutableStateFlow<DateAsk?>(null)
    val dateAsk: StateFlow<DateAsk?> = _dateAsk.asStateFlow()

    /** The login ended: state, not a callback, so a screen made again after rotation still hears it. */
    private val _finished = MutableStateFlow(false)
    val finished: StateFlow<Boolean> = _finished.asStateFlow()

    class DateAsk(val initialSeconds: Long?, val done: (Long?) -> Unit)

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
            _dateAsk.value = DateAsk(initialSeconds, done)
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

    /** The person answered the date, or left it. */
    fun dateAnswered() {
        _dateAsk.value = null
    }

    override fun onCleared() {
        session?.close()
    }
}
