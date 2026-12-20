package com.macedonga.visor.domain.repository.backup

import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.backup.RestoredBackup
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** Every setting in one file and back. */
interface BackupRepository {
    /** When a backup was last saved, if ever. */
    val last: StateFlow<Long?>

    /** The glasses' settings written and to write while a restore runs, null when none does. */
    val restoring: StateFlow<Pair<Int, Int>?>

    /** How the last restore of this run ended. */
    val restored: StateFlow<Result<RestoredBackup>?>
    suspend fun save(uri: String)

    /** Saves a full backup including keys and credentials, encrypted with [passphrase]. Clears [passphrase] before returning. */
    suspend fun saveEncrypted(uri: String, passphrase: CharArray)
    suspend fun read(uri: String): BackupFile?

    /** Decrypts an encrypted backup envelope with [passphrase]. Clears [passphrase] before returning. */
    suspend fun decrypt(envelope: JsonObject, passphrase: CharArray): JsonObject

    /** Restores [backup] in Visor's own scope, so leaving the page does not stop it; one restore at a time. */
    fun startRestore(backup: JsonObject, encrypted: Boolean = false)
}
