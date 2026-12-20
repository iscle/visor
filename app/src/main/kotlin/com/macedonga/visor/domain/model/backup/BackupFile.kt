package com.macedonga.visor.domain.model.backup

import kotlinx.serialization.json.JsonObject

/** A Visor backup file read from disk: either plain settings or a passphrase-encrypted envelope. */
sealed interface BackupFile {
    data class Plain(val data: JsonObject) : BackupFile
    data class Encrypted(val envelope: JsonObject, val savedAt: Long?) : BackupFile
}

const val MIN_PASSPHRASE_LENGTH = 8
