package com.macedonga.visor.domain.model.backup

/** Where the restore of this run stands. */
sealed interface RestoreState {
    data object Idle : RestoreState

    /** The glasses' settings written of [total]; both 0 before the glasses' part. */
    data class Running(val done: Int, val total: Int) : RestoreState
    data class Done(val backup: RestoredBackup) : RestoreState
    data class Failed(val cause: Throwable) : RestoreState
}
