package com.macedonga.visor.domain.repository.display

import com.macedonga.visor.domain.model.display.PrompterLook
import kotlinx.coroutines.flow.StateFlow

/** The teleprompter's text and look. */
interface PrompterScriptRepository {
    val text: StateFlow<String>
    val look: StateFlow<PrompterLook>
    fun setText(text: String)
    fun setLook(look: PrompterLook)
}
