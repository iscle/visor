package com.macedonga.visor.presentation.settings

import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clip
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.settings.CWW_KEY
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.assistant.WakePhraseRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.SettingsRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

/** A custom wake word enrolled on the glasses: the phrase, three takes on their microphone, their answer. Each visit starts over. */
@HiltViewModel
class WakeWordViewModel @Inject constructor(
    private val assistant: AssistantRepository,
    private val settings: SettingsRepository,
    connection: GlassesRepository,
    private val phrases: WakePhraseRepository,
) : ViewModel() {
    val settingsState: StateFlow<SettingsState> = settings.state

    // Enrolled on the glasses: each pair has its own phrase.
    private val pair = connection.pair.value

    private val _enrolled = MutableStateFlow(phrases.enrolled(pair)?.ifBlank { null })

    /** The phrase last enrolled from here. */
    val enrolled: StateFlow<String?> = _enrolled.asStateFlow()

    private val _step = MutableStateFlow<WakeStep>(WakeStep.Phrase)
    val step: StateFlow<WakeStep> = _step.asStateFlow()

    private val _phrase = MutableStateFlow("")
    val phrase: StateFlow<String> = _phrase.asStateFlow()

    /** How loud the voice is in the take under way, 0 to 1. */
    val level: StateFlow<Float> = assistant.wakeWord.level

    val phase: StateFlow<AssistantPhase> = assistant.phase

    private val clips = mutableListOf<ByteArray>()
    private var session: String? = null
    private var starting: Job? = null

    init {
        // A success that comes after the wait gave up still counts, here and on the screen.
        viewModelScope.launch {
            assistant.wakeWord.results.collect { r ->
                if (!r.success) return@collect
                val name = r.wakeword.ifEmpty { _phrase.value }
                // The Meta AI row's own model has no phrase of its own.
                if (name.isBlank()) return@collect
                keep(name)
                if (_step.value is WakeStep.Failed || _step.value is WakeStep.Enrolling) _step.value = WakeStep.Enrolled(name)
            }
        }
    }

    private fun keep(name: String) {
        phrases.keep(pair, name)
        assistant.customWakePhrase = name
        _enrolled.value = name
    }

    fun turnOff() {
        settings.write(CWW_KEY, "false")
    }

    fun enter() {
        clips.clear()
        _step.value = WakeStep.Phrase
        // A session left open (the app killed, a reinstall) keeps the glasses from waking on "Hey Meta".
        (phrases.openSessions(pair) - setOfNotNull(session)).forEach(::close)
    }

    /** Leaving mid-enrolment closes the session, so the glasses wake on the phrase again. */
    fun leave() {
        val open = session ?: return
        session = null
        close(open)
    }

    // Not on viewModelScope: leaving clears the model, and the close must still go out. One that did not stays listed.
    private fun close(id: String) {
        lasting.launch {
            if (assistant.wakeWord.end(id)) mark(id, open = false)
        }
    }

    private fun opened(id: String) = mark(id, open = true)

    private fun mark(id: String, open: Boolean) = phrases.mark(pair, id, open)

    fun value(key: String) = settings.value(key)

    override fun onCleared() = leave()

    fun setPhrase(text: String) {
        _phrase.value = text.trim()
    }

    fun begin() {
        val text = _phrase.value
        if (!validPhrase(text) || starting?.isActive == true) return
        clips.clear()
        leave()
        starting = viewModelScope.launch {
            session = assistant.wakeWord.begin(text)?.also(::opened) ?: run {
                _step.value = WakeStep.Failed(null, R.string.ww_no_link)
                return@launch
            }
            _step.value = WakeStep.Take(0)
        }
    }

    fun record() {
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
        val result = assistant.wakeWord.enroll(text, clips.toList())
        leave()
        if (result?.success == true) {
            val name = result.wakeword.ifEmpty { text }
            keep(name)
            _step.value = WakeStep.Enrolled(name)
        } else if (_step.value is WakeStep.Enrolling) {
            _step.value = WakeStep.Failed(result?.error?.ifEmpty { null }, R.string.ww_failed_body)
        }
    }

    fun retry() {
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
        private val lasting = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }
}
