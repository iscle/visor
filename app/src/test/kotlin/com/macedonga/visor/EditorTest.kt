package com.macedonga.visor

import androidx.compose.runtime.Composable
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.core.app.ApplicationProvider
import com.macedonga.visor.data.identity.text
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.settings.Control
import com.macedonga.visor.domain.model.settings.GlassesVoice
import com.macedonga.visor.presentation.assistant.questionWords
import com.macedonga.visor.presentation.common.copy
import com.macedonga.visor.presentation.language.label
import com.macedonga.visor.presentation.settings.components.BitsControl
import com.macedonga.visor.presentation.settings.components.ScheduleControl
import com.macedonga.visor.presentation.settings.components.words
import com.macedonga.visor.presentation.theme.VisorTheme
import dagger.hilt.android.EntryPointAccessors
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

/** The editors of the settings that pack several values into one, worked as a person would, and a few words only a screen reads. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h1600dp")
class EditorTest {
    @get:Rule val compose = createComposeRule()

    private val settings by lazy {
        EntryPointAccessors.fromApplication(ApplicationProvider.getApplicationContext<VisorApp>(), AppReach::class.java).theGlassesSettings().map
    }
    private val written = ArrayList<String>()

    private fun show(content: @Composable () -> Unit) = compose.setContent { VisorTheme { content() } }
    private fun tap(text: String, at: Int = 0) = compose.onAllNodesWithText(text)[at].performScrollTo().performClick()
    private fun press(text: String) = compose.onNodeWithText(text).performClick()

    private fun calendar(value: String?, enabled: Boolean = true) {
        val spec = settings.spec("continuous_ai_camera_calendar_and_profiles")
        show { ScheduleControl(spec, settings, value, enabled) { written += it } }
    }

    private fun plain(x: Any): Any = when (x) {
        is JSONObject -> x.keys().asSequence().associateWith { plain(x.get(it)) }
        is JSONArray -> List(x.length()) { plain(x.get(it)) }
        is Number -> x.toLong()
        else -> x
    }

    private fun assertWritten(json: String) = assertEquals(plain(JSONObject(json)), plain(JSONObject(written.single())))

    private val week = """{"version":3,"default":"Home","profiles":{
        "Work":{"settings":[{"name":"assistant_enabled","type":"bool","arg":true},{"name":"notification_volume","type":"int","arg":90}]},
        "Home":{"settings":[]},"Gym":{}},
        "schedule":[{"day":"mon","start":"08:00","end":"17:30","profile":"Work"},{"day":"sat","start":"10:00","end":"11:00","profile":"Gym"}]}"""

    @Test fun `renaming a profile renames it in the default and the windows`() {
        calendar(week)
        press("Edit")
        compose.onNodeWithText("Save").assertIsNotEnabled()
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Office ")
        compose.onNodeWithText("Save").assertIsEnabled()
        press("Save")
        assertWritten(week.replace("\"Work\"", "\"Office\"").replace("\"Gym\":{}", "\"Gym\":{\"settings\":[]}"))
    }

    @Test fun `removing a profile takes its windows, and the others still name theirs`() {
        calendar(week)
        press("Edit")
        tap("Remove")
        press("Save")
        assertWritten(
            """{"version":3,"default":"Home","profiles":{"Home":{"settings":[]},"Gym":{"settings":[]}},
            "schedule":[{"day":"sat","start":"10:00","end":"11:00","profile":"Gym"}]}""",
        )
    }

    @Test fun `removing the default profile makes the first one left the default, and the last one empties the value`() {
        calendar("""{"version":1,"default":"A","profiles":{"A":{},"B":{}},"schedule":[]}""")
        press("Edit")
        tap("Remove")
        press("Save")
        assertWritten("""{"version":1,"default":"B","profiles":{"B":{"settings":[]}},"schedule":[]}""")
        written.clear()
        press("Edit")
        tap("Remove")
        tap("Remove")
        press("Save")
        assertEquals(listOf(""), written)
    }

    @Test fun `a calendar is made from nothing`() {
        calendar(null)
        press("Edit")
        tap("Add a profile")
        tap("Add a profile")
        tap("Add a window")
        // The window's own day, then its profile: the last of the three rows of names.
        tap("Wed")
        compose.onAllNodesWithText("Profile 2").onLast().performScrollTo().performClick()
        compose.onNodeWithContentDescription("Increase").performScrollTo().performClick()
        press("Save")
        assertWritten(
            """{"version":2,"default":"Profile 1","profiles":{"Profile 1":{"settings":[]},"Profile 2":{"settings":[]}},
            "schedule":[{"day":"wed","start":"09:00","end":"17:00","profile":"Profile 2"}]}""",
        )
    }

    @Test fun `two profiles of one name cannot be saved`() {
        calendar(week)
        press("Edit")
        compose.onAllNodes(hasSetTextAction())[0].performTextReplacement("Home")
        compose.onNodeWithText("Save").assertIsNotEnabled()
    }

    @Test fun `a value that does not read is left alone`() {
        calendar("""{"profiles":{"A":7}}""")
        compose.onNodeWithText("The glasses hold a value Visor cannot read.").assertExists()
        compose.onNodeWithText("Edit").assertIsNotEnabled()
    }

    @Test fun `away from the glasses the calendar only shows`() {
        calendar(week, enabled = false)
        press("View")
        compose.onNodeWithText("From 08:00").assertExists()
        compose.onNodeWithText("Save").assertDoesNotExist()
        compose.onNodeWithText("Add a profile").assertDoesNotExist()
    }

    @Test fun `a packed number changes one field and keeps the rest`() {
        val spec = settings.spec("assistant_comms_provider_settings")
        // WhatsApp active, Messenger on, and bits above every field Visor maps.
        val value = 2L or (1L shl 8) or (1L shl 60)
        show { BitsControl(spec, spec.control as Control.Bits, "$value", true) { written += it } }
        press("Edit")
        tap("Messenger: on")
        tap("Instagram")
        compose.onNodeWithText("Stored as ${4L or (1L shl 60)}").assertExists()
        press("Save")
        assertEquals(listOf("${4L or (1L shl 60)}"), written)
    }

    @Test fun `words a screen works out`() {
        val said = ArrayList<String>()
        show {
            said.clear()
            for ((key, value) in listOf(
                "notification_volume" to "91", "notification_volume" to " ", "assistant_enabled" to "", "accessibility_display_daltonizer" to "0",
                "audio_balance" to "0.2", "current_media_provider" to "",
            )) said += settings.spec(key).words(value)
            val turn = TurnRecord("1", 0, "Why?")
            said += listOf(turn, turn.copy(question = " ", audio = "a.wav"), turn.copy(question = "")).map { it.questionWords() }
            said += listOf(GlassesVoice("a", R.string.voice_tone_low, "Aria"), GlassesVoice("b", R.string.voice_tone_low, "John", ai = true), GlassesVoice("c", R.string.voice_tone_low)).map { it.label() }
        }
        compose.waitForIdle()
        assertEquals(
            listOf("50%", "Not set", "Off", "Grayscale", "0.2", "None", "Why?", "Voice question", "…", "Aria", "John (AI voice)", "Low"),
            said,
        )
    }
}
