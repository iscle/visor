package com.macedonga.visor

import com.macedonga.visor.domain.model.assistant.CorrectionTone
import com.macedonga.visor.domain.model.assistant.Ear
import com.macedonga.visor.domain.model.assistant.FocusStyle
import com.macedonga.visor.domain.model.assistant.HearingAppState
import com.macedonga.visor.domain.model.assistant.HearingMode
import com.macedonga.visor.domain.model.assistant.HearingRefusal
import com.macedonga.visor.domain.model.assistant.HearingState
import com.macedonga.visor.domain.model.assistant.Thresholds
import com.macedonga.visor.domain.repository.assistant.HearingRepository
import com.macedonga.visor.domain.repository.settings.FeatureRepository
import com.macedonga.visor.domain.usecase.HearingTest
import java.lang.reflect.Proxy
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** The hearing test with the glasses: which tones, which thresholds, and how the correction comes on. */
class HearingTestTest {
    private val said = mutableListOf<String>()
    private var tested = 0

    private inner class Glasses(var plays: Boolean = true, var fits: Boolean = true, var runs: Boolean = true) : HearingRepository {
        override val state = MutableStateFlow(HearingState())
        override fun start(style: FocusStyle?) = error("not for the test")
        override fun startCorrection(test: Boolean) { said += if (test) "start test" else "start correction" }
        override fun stop() { said += "stop" }
        override suspend fun awaitRunning(mode: HearingMode, ms: Long): Boolean = runs.also { said += "await $mode" }
        override suspend fun awaitStopped(ms: Long) { said += "await stopped" }
        override suspend fun playTone(ear: Ear, hz: Int, dbHl: Int, on: Boolean): Boolean = plays.also { said += "${if (on) "play" else "silence"} $ear $hz $dbHl" }
        override suspend fun fit(left: Thresholds, right: Thresholds): Boolean = fits.also { said += "fit $left $right" }
        override fun tuneCorrection(tone: CorrectionTone) = error("not for the test")
        override fun resume() = error("not for the test")
    }

    private val features = Proxy.newProxyInstance(javaClass.classLoader, arrayOf(FeatureRepository::class.java)) { _, m, _ ->
        if (m.name == "hearingTested") { tested++; null } else error("not faked: ${m.name}")
    } as FeatureRepository

    @Test fun `the test starts the correction's setup and waits for it`() = runBlocking {
        val glasses = Glasses(runs = false)
        assertFalse(HearingTest(glasses, features).start())
        assertEquals(listOf("start test", "await CORRECTION_SETUP"), said)
    }

    @Test fun `the tones go left then right, 1, 2, 4 and 1 kHz again`() = runBlocking {
        val test = HearingTest(Glasses(), features)
        for (i in HearingTest.TONES.indices) test.tone(i, 40)
        assertEquals(
            listOf(1000, 2000, 4000, 1000).map { "play LEFT $it 40" } + listOf(1000, 2000, 4000, 1000).map { "play RIGHT $it 40" },
            said,
        )
    }

    @Test fun `a tone asked for again since is not played, and a refused one says so`() = runBlocking {
        val glasses = Glasses()
        val test = HearingTest(glasses, features)
        assertTrue(test.tone(0, 45) { false })
        assertEquals(emptyList<String>(), said)
        glasses.plays = false
        assertFalse(test.tone(1, 50))
        assertFalse(test.tone(1, 50, on = false))
        assertEquals(listOf("play LEFT 2000 50", "silence LEFT 2000 50"), said)
    }

    @Test fun `the thresholds are the last 1 kHz, the 2 and the 4 kHz of each ear, and a made fit counts as tested`() = runBlocking {
        val levels = intArrayOf(10, 20, 30, 40, 50, 60, 70, 15)
        assertTrue(HearingTest(Glasses(), features).fit(levels))
        assertEquals(listOf("fit ${Thresholds(40, 20, 30)} ${Thresholds(15, 60, 70)}"), said)
        assertEquals(1, tested)
        assertFalse(HearingTest(Glasses(fits = false), features).fit(levels))
        assertEquals(1, tested)
    }

    @Test fun `a correction already on is left on`() = runBlocking {
        val glasses = Glasses().apply { state.value = HearingState(run = HearingAppState.ON, mode = HearingMode.CORRECTION) }
        assertEquals(HearingTest.Correction.ON, HearingTest(glasses, features).turnOn())
        assertEquals(emptyList<String>(), said)
    }

    @Test fun `otherwise the setup stops and the correction starts, or says why not`() = runBlocking {
        assertEquals(HearingTest.Correction.ON, HearingTest(Glasses(), features).turnOn())
        assertEquals(listOf("stop", "await stopped", "start correction", "await CORRECTION"), said)
        val refused = Glasses(runs = false).apply { state.value = HearingState(refusal = HearingRefusal.ENABLE_FAILED) }
        assertEquals(HearingTest.Correction.ENABLE_FAILED, HearingTest(refused, features).turnOn())
        assertEquals(HearingTest.Correction.REFUSED, HearingTest(Glasses(runs = false), features).turnOn())
    }
}
