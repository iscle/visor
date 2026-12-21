package com.macedonga.visor

import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.WakeWordResult
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.assistant.*
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.presentation.settings.WakeStep
import com.macedonga.visor.presentation.settings.WakeWordViewModel
import java.lang.reflect.Proxy
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.*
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
    private val word = object : WakeWordRepository {
        override val results = MutableSharedFlow<WakeWordResult>(extraBufferCapacity = 1)
        override val level = MutableStateFlow(0f)
        override suspend fun begin(phrase: String) = "session"
        override suspend fun record(ms: Long): ByteArray? = ByteArray(8_000)
        override suspend fun enroll(phrase: String, clips: List<ByteArray>): WakeWordResult? = WakeWordResult(true, "", phrase, "", "").also { sent += phrase }
        override suspend fun end(session: String): Boolean { synchronized(closed) { closed += session }; return true }
    }
    private var heard: String? = null

    private inline fun <reified T> fake(vararg values: Pair<String, Any?>): T = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(T::class.java)) { _, m, a ->
        if (m.name == "setCustomWakePhrase") { heard = a[0] as String?; null } else values.toMap().let { if (m.name in it) it[m.name] else error("not faked: ${m.name}") }
    } as T

    private fun model() = WakeWordViewModel(
        fake<AssistantRepository>("getWakeWord" to word, "getPhase" to MutableStateFlow(AssistantPhase.entries.first())),
        fake<GlassesSettingsRepository>("getState" to MutableStateFlow(SettingsState())),
        fake<GlassesRepository>("getPairSerial" to pair), store, CoroutineScope(Dispatchers.Default),
    )

    @Test fun `the phrase shown and kept follows the pair`() {
        val m = model()
        assertEquals("Hey Ada", m.enrolled.value)
        pair.value = "B"
        assertNull(m.enrolled.value)
        word.results.tryEmit(WakeWordResult(true, "", "Hey Bob", "", ""))
        assertEquals(mapOf("A" to "Hey Ada", "B" to "Hey Bob"), store.phrases)
        assertEquals("Hey Bob", m.enrolled.value); assertEquals("Hey Bob", heard)
        pair.value = "A"
        assertEquals("Hey Ada", m.enrolled.value)
    }

    @Test fun `a phrase enrolled on its own screen shows on the Meta AI page's row`() {
        // Each screen has its own ViewModel now: the row's hears of the screen's enrolment through the store.
        val row = model()
        val screen = model()
        word.results.tryEmit(WakeWordResult(true, "", "Hey Cy", "", ""))
        assertEquals("Hey Cy", screen.enrolled.value)
        assertEquals("Hey Cy", row.enrolled.value)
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
        assertTrue(m.step.value is WakeStep.Failed)
        assertEquals(mapOf("A" to "Hey Ada"), store.phrases)
        m.begin()
        repeat(3) { m.record() }
        assertEquals(listOf("Hey Eve"), sent)
        assertEquals("Hey Eve", store.phrases["B"])
    }
}
