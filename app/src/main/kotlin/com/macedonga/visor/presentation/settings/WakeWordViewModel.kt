package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.di.ApplicationScope
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.settings.CWW_KEY
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.assistant.WakePhraseRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.usecase.Enrolment
import com.macedonga.visor.domain.usecase.WakeWordEnrolment
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

/** What the wake word screen and its row show. */
data class WakeWordUiState(
    val step: WakeStep,
    val phrase: String,
    /** How loud the voice is in the take under way, 0 to 1. */
    val level: Float,
    val phase: AssistantPhase,
    val settings: SettingsState,
    /** The phrase last enrolled from here on the current pair. */
    val enrolled: String?,
)

/** A custom wake word enrolled on the glasses: the phrase, three takes on their microphone, their answer. Each visit starts over. */
@HiltViewModel
class WakeWordViewModel @Inject constructor(
    private val assistant: AssistantRepository,
    private val settings: GlassesSettingsRepository,
    private val connection: GlassesRepository,
    private val phrases: WakePhraseRepository,
    private val enrolment: WakeWordEnrolment,
    @param:ApplicationScope private val lasting: CoroutineScope,
) : ViewModel(), WakeWordActions {
    // Enrolled on the glasses: each pair has its own phrase.
    private val _enrolled = MutableStateFlow(enrolment.enrolledOn())
    private val _step = MutableStateFlow<WakeStep>(WakeStep.Phrase)
    private val _phrase = MutableStateFlow("")

    val state: StateFlow<WakeWordUiState> = uiState(_step, _phrase, assistant.wakeWord.level, assistant.phase, settings.state, _enrolled) {
        WakeWordUiState(_step.value, _phrase.value, assistant.wakeWord.level.value, assistant.phase.value, settings.state.value, _enrolled.value)
    }

    private val clips = mutableListOf<ByteArray>()
    private var session: WakeWordEnrolment.Session? = null
    private var starting: Job? = null

    init {
        // Another screen's enrolment counts here too: each screen has its own ViewModel.
        viewModelScope.launch { connection.pairSerial.collect { _enrolled.value = enrolment.enrolledOn(it) } }
        viewModelScope.launch { phrases.kept.collect { _enrolled.value = enrolment.enrolledOn() } }
        // A success that comes after the wait gave up still counts, here and on the screen.
        viewModelScope.launch {
            assistant.wakeWord.results.collect { r ->
                if (!r.success) return@collect
                val name = r.wakeword.ifEmpty { _phrase.value }
                // The Meta AI row's own model has no phrase of its own.
                if (name.isBlank()) return@collect
                keep(connection.pairSerial.value, name)
                if (_step.value is WakeStep.Failed || _step.value is WakeStep.Enrolling) _step.value = WakeStep.Enrolled(name)
            }
        }
    }

    private fun keep(pair: String?, name: String) {
        if (enrolment.keep(pair, name)) _enrolled.value = name
    }

    override fun turnOff() {
        settings.write(CWW_KEY, "false")
    }

    fun enter() {
        clips.clear()
        _step.value = WakeStep.Phrase
        // A session left open (the app killed, a reinstall) keeps the glasses from waking on "Hey Meta".
        enrolment.leftOpen(kept = session).forEach(::close)
    }

    /** Leaving mid-enrolment closes the session, so the glasses wake on the phrase again. */
    fun leave() {
        val open = session ?: return
        session = null
        close(open)
    }

    // On the app's scope: leaving clears the model, and the close must still go out. One that did not stays listed,
    // as does one on a pair that is no longer the current one.
    private fun close(open: WakeWordEnrolment.Session) {
        lasting.launch { enrolment.close(open) }
    }

    override fun value(key: String): String? = settings.value(key)

    override fun onCleared() = leave()

    fun setPhrase(text: String) {
        _phrase.value = text.trim()
    }

    override fun begin() {
        val text = _phrase.value
        if (!validPhrase(text) || starting?.isActive == true) return
        clips.clear()
        leave()
        starting = viewModelScope.launch {
            session = enrolment.begin(text) ?: run {
                _step.value = WakeStep.Failed(null, R.string.ww_no_link)
                return@launch
            }
            _step.value = WakeStep.Take(0)
        }
    }

    override fun record() {
        val take = _step.value as? WakeStep.Take ?: return
        if (take.recording) return
        _step.value = take.copy(recording = true, missed = false)
        viewModelScope.launch {
            val clip = assistant.wakeWord.record()
            if (clip == null || clip.size < MIN_BYTES) {
                _step.value = take.copy(recording = false, missed = true)
                return@launch
            }
            clips += clip
            if (clips.size < TAKES) _step.value = WakeStep.Take(clips.size) else enroll()
        }
    }

    private suspend fun enroll() {
        _step.value = WakeStep.Enrolling
        val text = _phrase.value
        val pair = session?.pair ?: connection.pairSerial.value
        // The takes are for the pair they were begun on; another that took its place meanwhile does not get them.
        val result = enrolment.enroll(pair, text, clips.toList())
        leave()
        val why = when (result) {
            is Enrolment.Enrolled -> {
                keep(pair, result.wakeword)
                _step.value = WakeStep.Enrolled(result.wakeword)
                return
            }
            is Enrolment.Rejected -> result.error.ifEmpty { null }
            Enrolment.NoAnswer, Enrolment.PairChanged -> null
        }
        if (_step.value is WakeStep.Enrolling) _step.value = WakeStep.Failed(why, R.string.ww_failed_body)
    }

    override fun retry() {
        leave()
        clips.clear()
        _step.value = WakeStep.Phrase
    }

    companion object {
        const val TAKES = 3
        const val MIN_LETTERS = 4

        /** Any phrase the wearer records, one word or several, of at least [MIN_LETTERS] letters. */
        fun validPhrase(text: String): Boolean = text.trim().length >= MIN_LETTERS
        // A quarter second of 16 kHz 16-bit audio: anything shorter is no phrase.
        private const val MIN_BYTES = 8_000
    }
}

/** What the wake word's steps can do, and the settings they read. */
interface WakeWordActions {
    fun value(key: String): String?
    fun begin()
    fun turnOff()
    fun record()
    fun retry()
}
