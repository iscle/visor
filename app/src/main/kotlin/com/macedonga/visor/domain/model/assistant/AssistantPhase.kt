package com.macedonga.visor.domain.model.assistant

enum class AssistantPhase { OFF, WAITING, REGISTERING, LISTENING, THINKING, SPEAKING }

/** The problem of an answer that came after the glasses had closed its turn: kept, never spoken. */
const val ANSWER_TOO_LATE = "too late for the glasses"

/** The problem of a turn the glasses did themselves, with no answer from Visor. */
const val ON_GLASSES = "done on the glasses"

/** The diary's answer for a turn that only acted: its actions' names. */
internal fun List<ToolAction>.asAnswer() = joinToString { it.what }

/** A turn whose diary answer is only its actions' names. */
val TurnRecord.onlyActed: Boolean get() = actions.isNotEmpty() && answer == actions.asAnswer()
