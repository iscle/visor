package com.macedonga.visor

import android.app.Application
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.macedonga.visor.domain.model.media.LiveOverlay
import com.macedonga.visor.presentation.features.HearingTestActions
import com.macedonga.visor.presentation.features.HearingTestViewModel
import com.macedonga.visor.presentation.features.TestStep
import com.macedonga.visor.presentation.features.TestStepContent
import com.macedonga.visor.presentation.live.LiveOverlayRows
import com.macedonga.visor.presentation.theme.VisorTheme
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** A screen hands its parts state and what to do, never its ViewModel: the parts work with a fake, and none takes one again. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], application = Application::class)
class ChildComposableTest {
    @get:Rule val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) = compose.setContent { VisorTheme { content() } }

    private class Heard : HearingTestActions {
        val calls = ArrayList<String>()
        override fun answer(rating: Int) { calls += "answer $rating" }
        override fun begin() { calls += "begin" }
        override fun nudge(up: Boolean) { calls += "nudge $up" }
        override fun loudest() { calls += "loudest" }
        override fun next() { calls += "next" }
        override fun retry() { calls += "retry" }
    }

    @Test fun `the hearing test's steps act through what they are given`() {
        val heard = Heard()
        var step by mutableStateOf<TestStep>(TestStep.Ready)
        show { TestStepContent(step, heard) }
        compose.onNodeWithText("Start").performClick()
        step = TestStep.Who
        compose.onNodeWithText("Mild to moderate hearing loss").performClick()
        step = TestStep.Failed(R.string.done)
        compose.onNodeWithText("Try again").performClick()
        assertEquals(listOf("begin", "answer ${HearingTestViewModel.RATING_MILD}", "retry"), heard.calls)
    }

    @Test fun `an overlay row says which overlay and which way`() {
        val set = ArrayList<Pair<LiveOverlay, Boolean>>()
        show { LiveOverlayRows(setOf(LiveOverlay.HEAT)) { overlay, on -> set += overlay to on } }
        compose.onNodeWithText("Heat and battery").performClick()
        compose.onNodeWithText("Grid").performClick()
        assertEquals(listOf(LiveOverlay.HEAT to false, LiveOverlay.GRID to true), set)
    }

    @Test fun `no part of a screen takes a ViewModel`() {
        // A screen takes its own as `model: X = hiltViewModel()`; anything else gets state and lambdas.
        val root = File("src/main/kotlin/com/macedonga/visor/presentation")
        val found = root.walkTopDown().filter { it.extension == "kt" }.flatMap { file ->
            val text = file.readText()
            Regex("""\bfun\s+(?:[\w<>.]+\.)?(\w+)\s*\(""").findAll(text).flatMap { m ->
                parameters(text, m.range.last).filter { p ->
                    Regex("""^\s*(?:@\S+\s+)*\w+\s*:\s*\w*ViewModel\b(?!\.)""").containsMatchIn(p) && !p.contains("hiltViewModel()")
                }.map { "${file.name}: ${m.groupValues[1]}(${it.trim()})" }
            }
        }.toList()
        assertEquals(emptyList<String>(), found)
    }

    /** The parameters of the list that opens at [open], split at its own commas. */
    private fun parameters(text: String, open: Int): List<String> {
        val out = ArrayList<String>()
        var depth = 0
        val now = StringBuilder()
        for (i in open + 1 until text.length) {
            when (val c = text[i]) {
                '(', '<', '{', '[' -> { depth++; now.append(c) }
                ')', '>', '}', ']' -> {
                    if (depth == 0 && c == ')') { out += now.toString(); return out.filter { it.isNotBlank() } }
                    // "->" is not a closing bracket.
                    if (!(c == '>' && i > 0 && text[i - 1] == '-')) depth--
                    now.append(c)
                }
                ',' -> if (depth == 0) { out += now.toString(); now.clear() } else now.append(c)
                else -> now.append(c)
            }
        }
        return out
    }
}
