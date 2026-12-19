package com.macedonga.visor.domain.model.assistant

/** What the glasses answered to an enrolment. */
data class WakeWordResult(val success: Boolean, val error: String, val wakeword: String, val transcript: String, val enrollmentId: String)
