package com.macedonga.visor.domain.model.backup

/** The restore outcome: unwritten glasses settings, voice check, and whether credentials/identities came back. */
data class RestoredBackup(
    val notWritten: Int,
    val voiceChecked: Boolean,
    val credentialsRestored: Boolean = false,
    val identitiesRestored: Int = 0,
)
