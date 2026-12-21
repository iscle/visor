package com.macedonga.visor

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Test

/** A screen reads one [state] from its ViewModel: what else a ViewModel shows as a flow is named here, with why. */
class ViewModelStateTest {
    @Test fun `each ViewModel shows one state`() {
        val found = File("src/main/kotlin/com/macedonga/visor/presentation").walkTopDown()
            .filter { it.name.endsWith("ViewModel.kt") }
            .flatMap { file -> flows(file.readText()).filter { it != "state" }.map { "${file.nameWithoutExtension}.$it" } }
            .filter { it !in ALLOWED }.sorted().toList()
        assertEquals("", found.joinToString("\n"))
    }

    @Test fun `no ViewModel keeps Compose state of its own`() {
        val found = File("src/main/kotlin/com/macedonga/visor/presentation").walkTopDown()
            .filter { it.name.endsWith("ViewModel.kt") && COMPOSE_STATE.containsMatchIn(it.readText()) }
            .map { it.nameWithoutExtension }.sorted().toList()
        assertEquals(emptyList<String>(), found)
    }

    @Test fun `the scan sees a public flow and lets private ones and other classes be`() {
        val text = """
            interface Actions {
                val words: StateFlow<String>
            }
            class ProbeViewModel @Inject constructor() : ViewModel() {
                private val _busy = MutableStateFlow(false)
                val busy: StateFlow<Boolean> = _busy.asStateFlow()
                val state: StateFlow<ProbeUiState> = uiState(_busy) { ProbeUiState(_busy.value) }
                override val events = log.lines.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
                val map: SettingsMap get() = settings.map
            }
        """.trimIndent()
        assertEquals(listOf("busy", "state", "events"), flows(text))
    }

    /** The public vals of the ViewModel class in [text] that are flows. */
    private fun flows(text: String): List<String> {
        val start = CLASS.find(text)?.range?.first ?: return emptyList()
        val body = text.substring(start).let { it.substring(0, END.find(it)?.range?.first ?: it.length) }
        return VAL.findAll(body).filter { FLOW.containsMatchIn(it.groupValues[2]) }.map { it.groupValues[1] }.toList()
    }

    private companion object {
        val CLASS = Regex("^class \\w+ViewModel\\b", RegexOption.MULTILINE)
        val END = Regex("^}", RegexOption.MULTILINE)
        val VAL = Regex("^    (?:override )?val (\\w+)([^\\n]*)", RegexOption.MULTILINE)
        val FLOW = Regex("Flow|stateIn|asStateFlow")
        val COMPOSE_STATE = Regex("by mutableStateOf|mutableStateListOf|mutableStateMapOf|mutable(Int|Float|Long)StateOf")

        val ALLOWED = setOf(
            // The stream's numbers change many times a second: only what shows them is drawn again.
            "LiveViewModel.metrics",
            // A text field's own text: through the state it would come back a frame late and move the cursor.
            "PrompterViewModel.text",
            // The band's gestures as they come, for the lesson to judge: as state, two quick ones would be one.
            "GesturesViewModel.gestures",
        )
    }
}
