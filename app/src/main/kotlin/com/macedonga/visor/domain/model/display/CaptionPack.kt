package com.macedonga.visor.domain.model.display

enum class PackStep { DOWNLOADING, SENDING, INSTALLING }

/** Why an install stopped, for the screen; the event log keeps the details. */
enum class PackTrouble { NO_PACK, NO_SPACE, DOWNLOAD, GLASSES }

sealed interface PackWork {
    data object Idle : PackWork
    data class Working(val feature: String, val step: PackStep, val done: Long = 0, val total: Long = 0) : PackWork
    /** [bytes]: the free space a NO_SPACE install needs. */
    data class Failed(val feature: String, val trouble: PackTrouble, val bytes: Long = 0) : PackWork
}
