package com.macedonga.visor.domain.model.display

enum class PrompterPhase { IDLE, STARTING, SHOWING, CLOSING }

/** [refusal] is the app manager's code when the glasses would not open it; [shown] and [look] what they have. */
data class PrompterState(
    val phase: PrompterPhase = PrompterPhase.IDLE,
    val refusal: Long? = null,
    val shown: String? = null,
    val look: PrompterLook? = null,
)

/** How the script shows: its size in sp on the glasses, its scroll speed (the glasses' default is 32), paged or scrolled. */
data class PrompterLook(val sizeSp: Double = 35.0, val speed: Double = 32.0, val paged: Boolean = false, val followVoice: Boolean = false)
