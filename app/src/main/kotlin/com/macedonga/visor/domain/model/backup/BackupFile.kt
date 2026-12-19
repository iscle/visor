package com.macedonga.visor.domain.model.backup

import org.json.JSONObject

/** A Visor backup file read from disk: either plain settings or a passphrase-encrypted envelope. */
sealed interface BackupFile {
    data class Plain(val data: JSONObject) : BackupFile
    data class Encrypted(val envelope: JSONObject, val savedAt: Long?) : BackupFile
}

const val MIN_PASSPHRASE_LENGTH = 8
