package com.macedonga.visor.domain.model.display

enum class PackPhase { DOWNLOADING, SENDING, INSTALLING }

/** Why an install stopped, for the screen; the event log keeps the details. */
enum class PackFailure { NO_PACK, NO_SPACE, DOWNLOAD, GLASSES }

sealed interface PackWork {
    data object Idle : PackWork
    data class Working(val feature: String, val step: PackPhase, val done: Long = 0, val total: Long = 0) : PackWork
    /** [bytes]: the free space a NO_SPACE install needs. */
    data class Failed(val feature: String, val trouble: PackFailure, val bytes: Long = 0) : PackWork
}
