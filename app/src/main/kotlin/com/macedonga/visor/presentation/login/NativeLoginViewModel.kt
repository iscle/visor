package com.macedonga.visor.presentation.login

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.provider.Settings
import android.view.accessibility.AccessibilityManager
import androidx.browser.customtabs.CustomTabsIntent
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.login.bloks.BloksHost
import com.macedonga.visor.domain.login.bloks.BloksSession
import com.macedonga.visor.domain.model.account.AuthorizeRequest
import com.macedonga.visor.domain.repository.account.LoginRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

@HiltViewModel
class NativeLoginViewModel @Inject constructor(val login: LoginRepository, @ApplicationContext private val context: Context) : ViewModel() {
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

    class DateAsk(val initialSeconds: Long?, val done: (Long?) -> Unit)

    private val host = object : BloksHost {
        override fun openUrl(url: String) {
            runCatching {
                val tab = CustomTabsIntent.Builder().build()
                tab.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                tab.launchUrl(context, Uri.parse(url))
            }
        }

        override fun haptic() {
            runCatching {
                val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator
                vibrator?.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
            }
        }

        override fun shareText(text: String) {
            runCatching { com.macedonga.visor.presentation.common.shareText(context, text) }
        }

        override fun dial(number: String) {
            runCatching { context.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
        }

        override fun copy(text: String) = com.macedonga.visor.presentation.common.copy(context, text)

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
        override val fontScale: Float get() = context.resources.configuration.fontScale
        override val densityDpi: Int get() = context.resources.displayMetrics.densityDpi
        override val screenReader: Boolean
            get() = context.getSystemService(AccessibilityManager::class.java)?.let { it.isEnabled && it.isTouchExplorationEnabled } == true
        override val reduceMotion: Boolean
            get() = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f
    }

    /** Starts once per login request; the session outlives recomposition and rotation with this model. */
    fun start(onDone: () -> Unit): BloksSession? {
        val request = login.pending ?: return null
        session?.takeIf { startedFor === request }?.let { return it }
        session?.close()
        startedFor = request
        _state.value = null
        _secure.value = false
        _keepOn.value = false
        _dateAsk.value = null
        return login.nativeSession(darkMode = true, host = host).also { s ->
            session = s
            s.onState = { _state.value = it }
            s.onOutcome = { outcome ->
                login.finishNative(outcome)
                Handler(Looper.getMainLooper()).post(onDone)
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
