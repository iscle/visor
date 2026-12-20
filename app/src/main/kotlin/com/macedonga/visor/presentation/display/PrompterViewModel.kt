package com.macedonga.visor.presentation.display

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.model.display.PrompterState
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.repository.display.PrompterScriptRepository
import com.macedonga.visor.domain.repository.display.TeleprompterRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.StateFlow
import javax.inject.Inject

/** What the prompter screen shows. */
data class PrompterUiState(
    val look: PrompterLook,
    val prompter: PrompterState,
    val glasses: GlassesState,
)

@HiltViewModel
class PrompterViewModel @Inject constructor(
    private val script: PrompterScriptRepository,
    private val prompterRepository: TeleprompterRepository,
    private val connection: GlassesRepository,
) : ViewModel() {
    val state: StateFlow<PrompterUiState> =
        uiState(script.look, prompterRepository.state, connection.state) {
            PrompterUiState(
                script.look.value,
                prompterRepository.state.value,
                connection.state.value
            )
        }

    val text: StateFlow<String> = script.text

    fun show(text: String, look: PrompterLook) = prompterRepository.show(text, look)

    fun close() = prompterRepository.close()

    fun setText(text: String) = script.setText(text)

    fun setLook(look: PrompterLook) = script.setLook(look)
}
