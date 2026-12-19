package com.macedonga.visor.domain.model.media

/** A recording in progress: when it began, by the wall clock. */
data class RecordingState(val since: Long)

/** How asking for a recording went: [NOT_READY] before the stream has said what it is. */
enum class RecordStart { STARTED, NOT_READY, FAILED }
