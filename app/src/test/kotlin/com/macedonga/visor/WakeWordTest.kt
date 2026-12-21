package com.macedonga.visor

import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.WakeWordResult
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.*
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.domain.usecase.Enrolment
import com.macedonga.visor.domain.usecase.WakeWordEnrolment
import com.macedonga.visor.presentation.settings.WakeStep
import com.macedonga.visor.presentation.settings.WakeWordViewModel
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A wake word belongs to the pair it was enrolled on, whichever pair is current when the model was made. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class WakeWordTest {
    private val pair = MutableStateFlow<String?>("A")
    private val closed = mutableListOf<String>()
    private val sent = mutableListOf<String>()
    private val store = object : WakePhraseRepository {
        val phrases = mutableMapOf<String?, String>("A" to "Hey Ada")
        val open = mutableMapOf<String?, Set<String>>()
        override val kept = MutableStateFlow(0)
        override fun enrolled(pair: String?) = phrases[pair]
        override fun keep(pair: String?, phrase: String) { phrases[pair] = phrase; kept.value++ }
        override fun openSessions(pair: String?) = open[pair].orEmpty()
        override fun mark(pair: String?, session: String, open: Boolean) { synchronized(this.open) { this.open[pair] = if (open) openSessions(pair) + session else openSessions(pair) - session } }
    }
    // What the glasses answer the takes with: a success by default.
    private var answer: (String) -> WakeWordResult? = { phrase -> WakeWordResult(true, "", phrase, "", "") }
    private val word = object : WakeWordRepository {
        override val results = MutableSharedFlow<WakeWordResult>(extraBufferCapacity = 1)
        override val level = MutableStateFlow(0f)
        override suspend fun begin(phrase: String) = "session"
        override suspend fun record(ms: Long): ByteArray? = ByteArray(8_000)
        override suspend fun enroll(phrase: String, clips: List<ByteArray>): WakeWordResult? = answer(phrase).also { sent += phrase }
        override suspend fun end(session: String): Boolean { synchronized(closed) { closed += session }; return true }
    }
    private var heard: String? = null

    private inline fun <reified T> fake(vararg values: Pair<String, Any?>): T = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, a ->
        if (m.name == "setCustomWakePhrase") { heard = a[0] as String?; null } else values.toMap().let { if (m.name in it) it[m.name] else error("not faked: ${m.name}") }
    } as T

    private val assistant get() = fake<AssistantRepository>("getWakeWord" to word, "getPhase" to MutableStateFlow(AssistantPhase.entries.first()))
    private val glasses get() = fake<GlassesRepository>("getPairSerial" to pair)

    // Watched, as a screen does: the state is kept up only then.
    private fun model(): WakeWordViewModel {
        val assistant = assistant
        val glasses = glasses
        return WakeWordViewModel(
            assistant, fake<GlassesSettingsRepository>("getState" to MutableStateFlow(SettingsState())), glasses, store,
            WakeWordEnrolment(assistant, glasses, store), CoroutineScope(Dispatchers.Default),
        ).also { m -> m.viewModelScope.launch { m.state.collect {} } }
    }

    @Test fun `the phrase shown and kept follows the pair`() {
        val m = model()
        until("m shows Hey Ada") { m.state.value.enrolled == "Hey Ada" }
        pair.value = "B"
        until("m shows none") { m.state.value.enrolled == null }
        word.results.tryEmit(WakeWordResult(true, "", "Hey Bob", "", ""))
        assertEquals(mapOf("A" to "Hey Ada", "B" to "Hey Bob"), store.phrases)
        until("m shows Hey Bob") { m.state.value.enrolled == "Hey Bob" }; assertEquals("Hey Bob", heard)
        pair.value = "A"
        until("m shows Hey Ada") { m.state.value.enrolled == "Hey Ada" }
    }

    @Test fun `a phrase enrolled on its own screen shows on the Meta AI page's row`() {
        // Each screen has its own ViewModel now: the row's hears of the screen's enrolment through the store.
        val row = model()
        val screen = model()
        word.results.tryEmit(WakeWordResult(true, "", "Hey Cy", "", ""))
        until("screen shows Hey Cy") { screen.state.value.enrolled == "Hey Cy" }
        until("row shows Hey Cy") { row.state.value.enrolled == "Hey Cy" }
    }

    @Test fun `a session is closed only on the pair it was opened on`() {
        val m = model()
        m.setPhrase("Hey Ada"); m.begin()
        assertEquals(setOf("session"), store.openSessions("A"))
        pair.value = "B"
        m.leave(); Thread.sleep(200)
        assertEquals(emptyList<String>(), closed); assertEquals(setOf("session"), store.openSessions("A"))
        pair.value = "A"
        m.enter(); Thread.sleep(200)
        assertEquals(listOf("session"), closed); assertEquals(emptySet<String>(), store.openSessions("A"))
    }

    @Test fun `takes go only to the pair they were begun on`() {
        val m = model()
        m.setPhrase("Hey Eve"); m.begin()
        repeat(2) { m.record() }
        pair.value = "B"
        m.record()
        assertEquals(emptyList<String>(), sent)
        until("the failure") { m.state.value.step is WakeStep.Failed }
        assertEquals(mapOf("A" to "Hey Ada"), store.phrases)
        m.begin()
        repeat(3) { m.record() }
        assertEquals(listOf("Hey Eve"), sent)
        assertEquals("Hey Eve", store.phrases["B"])
    }

    @Test fun `the takes' answer becomes an enrolment`() = runBlocking {
        val enrolment = WakeWordEnrolment(assistant, glasses, store)
        val takes = listOf(ByteArray(8_000))
        assertEquals(Enrolment.Enrolled("Hey Ada"), enrolment.enroll("A", "Hey Ada", takes))
        answer = { WakeWordResult(true, "", "", "", "") }
        assertEquals("the phrase, when the glasses name none", Enrolment.Enrolled("Hey Ada"), enrolment.enroll("A", "Hey Ada", takes))
        answer = { WakeWordResult(false, "too quiet", "", "", "") }
        assertEquals(Enrolment.Rejected("too quiet"), enrolment.enroll("A", "Hey Ada", takes))
        answer = { null }
        assertEquals(Enrolment.NoAnswer, enrolment.enroll("A", "Hey Ada", takes))
        sent.clear()
        assertEquals(Enrolment.PairChanged, enrolment.enroll("B", "Hey Ada", takes))
        assertEquals(emptyList<String>(), sent)
    }

    @Test fun `a refusal says the glasses' words, and nothing is kept`() {
        answer = { WakeWordResult(false, "too quiet", "", "", "") }
        val m = model()
        m.setPhrase("Hey Eve"); m.begin()
        repeat(3) { m.record() }
        until("the failure") { m.state.value.step is WakeStep.Failed }
        assertEquals("too quiet", (m.state.value.step as WakeStep.Failed).why)
        assertEquals(mapOf("A" to "Hey Ada"), store.phrases)
    }
}
