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

        val ALLOWED = setOf(
            // Not yet folded into their state.
            "MetaAiViewModel.turns", "MetaAiViewModel.days", "MetaAiViewModel.memoriesState",
            "GesturesViewModel.gestures", "PrompterViewModel.text",
            "FeaturesViewModel.section", "FeaturesViewModel.details", "FeaturesViewModel.featuresState",
            "FeaturesViewModel.hearingState", "FeaturesViewModel.tested",
            "GalleryViewModel.progress", "GalleryViewModel.problem", "GalleryViewModel.placesPutOff",
            "HomeViewModel.forcedMood", "HomeViewModel.forcedVariant", "HomeViewModel.fresh", "HomeViewModel.glasses",
            "LiveViewModel.decodedSize", "LiveViewModel.settings", "LiveViewModel.status", "LiveViewModel.turns",
            "LiveViewModel.assistantPhase", "LiveViewModel.since", "LiveViewModel.recording", "LiveViewModel.broadcast",
            "LiveViewModel.stats", "LiveViewModel.auto", "LiveViewModel.rung", "LiveViewModel.device",
            "LiveViewModel.health", "LiveViewModel.notice",
            "NativeLoginViewModel.secure", "NativeLoginViewModel.keepOn", "NativeLoginViewModel.dateAsk",
            "NativeLoginViewModel.finished", "NavViewModel.connected",
            "OnboardingViewModel.debugPage", "OnboardingViewModel.debugDemoAt", "OnboardingViewModel.loginStatus",
            "OnboardingViewModel.bandStatus", "OnboardingViewModel.heard",
            "AccountsViewModel.busy", "AppsViewModel.networkOn", "AppsViewModel.lan", "AppsViewModel.programs",
            "AppsViewModel.developerOn", "AppsViewModel.tokenRequired", "AppsViewModel.token", "AppsViewModel.product",
            "FlagsViewModel.notes", "GlassesPageViewModel.glasses",
            "TopicViewModel.notificationsOn", "TopicViewModel.mutedApps", "TopicViewModel.importMode",
            "TopicViewModel.photosAlbum", "TopicViewModel.videosAlbum", "TopicViewModel.albumsMoving",
            "TopicViewModel.albumsTogether", "TopicViewModel.product",
            "WakeWordViewModel.settingsState", "WakeWordViewModel.enrolled", "WakeWordViewModel.step",
            "WakeWordViewModel.phrase", "WakeWordViewModel.level", "WakeWordViewModel.phase",
            "WebAppsViewModel.toolsOn", "WebAppsViewModel.toolsSaving", "WebAppsViewModel.toolsProblem",
            "WebAppsViewModel.access", "WebAppsViewModel.bluetoothOrigins", "WebAppsViewModel.configBusy",
            "WebAppsViewModel.saving", "WebAppsViewModel.problem", "WebAppsViewModel.saved",
            "WifiNetworksViewModel.busy", "SettingsHostViewModel.settingsState",
        )
    }
}
