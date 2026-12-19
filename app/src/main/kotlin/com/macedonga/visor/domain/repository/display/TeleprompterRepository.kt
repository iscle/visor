package com.macedonga.visor.domain.repository.display

import com.macedonga.visor.domain.model.display.PrompterLook
import com.macedonga.visor.domain.model.display.PrompterState
import kotlinx.coroutines.flow.StateFlow

/** The teleprompter on the glasses' display. */
interface TeleprompterRepository {
    val state: StateFlow<PrompterState>

    /** Put [text] on the glasses, or replace what they show. */
    fun show(text: String, look: PrompterLook)
    fun close()
}
