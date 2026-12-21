package com.macedonga.visor.domain.model.assistant

enum class AssistantPhase { OFF, WAITING, REGISTERING, LISTENING, THINKING, SPEAKING }

/** The diary's answer for a turn that only acted: its actions' names. */
internal fun List<ToolAction>.asAnswer() = joinToString { it.what }
