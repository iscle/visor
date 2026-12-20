package com.macedonga.visor

import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.test.core.app.ActivityScenario
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.presentation.assistant.Speech
import com.macedonga.visor.presentation.assistant.rememberSpeech
import com.macedonga.visor.presentation.gallery.GalleryScreen
import com.macedonga.visor.presentation.stage.LightFrame
import com.macedonga.visor.presentation.theme.VisorTheme
import java.time.Duration
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer
import org.robolectric.shadows.ShadowLooper

/** The two settings only a screen shows the effect of. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ScreenSettingsTest {
    @Before fun keys() = FakeKeystore.install()

    /** An activity showing [content], its frames 60 a second on the clock the test moves; on their own they never end. */
    private fun onScreen(content: @Composable () -> Unit, look: (View) -> Unit) {
        ActivityScenario.launch(TestHost::class.java).use { scenario ->
            lateinit var root: View
            scenario.onActivity {
                ShadowChoreographer.setPaused(true)
                ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
                it.setContent(content = content)
                root = it.window.decorView
            }
            try {
                look(root)
            } finally {
                scenario.onActivity { it.setContent {} }
                ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
                ShadowChoreographer.setPaused(false)
            }
        }
        // The last frame asked for, so the next activity gets its own.
        ShadowLooper.idleMainLooper(100, TimeUnit.MILLISECONDS)
    }

    /** How many letters of a 100-letter answer show after 2 s of the glasses speaking; they then speak until [endMs]. */
    private fun shownAfterTwoSeconds(endMs: Long): Int {
        var attention: String? = "RESPONDING"
        var shown = 0
        val turns = mutableStateOf(emptyList<TurnRecord>())
        val assistant = graph().assistantRepository()
        lateinit var speech: Speech
        onScreen({ speech = rememberSpeech(turns.value, { attention }, LightFrame(), { assistant.speechPace }, { assistant.speechPace = it }) }) {
            fun pass(ms: Long) = repeat((ms / 16).toInt()) { ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS) }
            pass(100)
            turns.value = listOf(TurnRecord("i", System.currentTimeMillis(), "?", "word ".repeat(20)))
            pass(2_000)
            shown = speech.shown
            pass(endMs - 2_000)
            attention = null
            pass(200)
            assertFalse(speech.active)
        }
        return shown
    }

    @Test fun `answers show at the pace the glasses last spoke at`() {
        val first = shownAfterTwoSeconds(endMs = 3_000)
        // 15 letters a second until the glasses have spoken once.
        assertTrue("$first", first in 25..35)
        restart(graph())
        // 100 letters in 3 s moved it to about 22.
        val second = shownAfterTwoSeconds(endMs = 12_000)
        assertTrue("$second", second in 38..50)
        restart(graph())
        val third = shownAfterTwoSeconds(endMs = 3_000)
        assertTrue("$third", third in 28..37)
    }

    private fun View.roots(): List<RootForTest> =
        listOfNotNull(this as? RootForTest) + ((this as? ViewGroup)?.let { g -> (0 until g.childCount).flatMap { g.getChildAt(it).roots() } }.orEmpty())

    private fun SemanticsNode.all(): List<SemanticsNode> = listOf(this) + children.flatMap { it.all() }

    private fun onGallery(look: (() -> List<SemanticsNode>) -> Unit) = onScreen({ VisorTheme { GalleryScreen() } }) { root ->
        look { root.roots().flatMap { it.semanticsOwner.rootSemanticsNode.all() } }
    }

    /** [until] with the clock running, for what a screen shows some frames later. */
    private fun frames(what: String, done: () -> Boolean) = until(what) {
        ShadowLooper.idleMainLooper(16, TimeUnit.MILLISECONDS)
        done()
    }

    private fun List<SemanticsNode>.saying(text: Int) =
        filter { n -> n.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == visor.getString(text) } }

    @Test fun `photos' places are asked about until put off`() {
        onGallery { nodes ->
            frames("the question") { nodes().saying(R.string.places_title).isNotEmpty() }
            nodes().saying(R.string.gallery_not_now).firstNotNullOf { it.config.getOrNull(SemanticsActions.OnClick) }.action!!.invoke()
            frames("the question gone") { nodes().saying(R.string.places_title).isEmpty() }
        }
        restart(graph())
        onGallery { nodes ->
            frames("the gallery") { nodes().saying(R.string.gallery_title).isNotEmpty() }
            assertEquals(emptyList<SemanticsNode>(), nodes().saying(R.string.places_title))
        }
    }
}
