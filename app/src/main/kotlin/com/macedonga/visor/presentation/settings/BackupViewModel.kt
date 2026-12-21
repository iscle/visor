package com.macedonga.visor.presentation.settings

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.backup.RestoredBackup
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.model.settings.SettingsState
import com.macedonga.visor.domain.repository.backup.BackupRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.GlassesSettingsRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow
import kotlinx.serialization.json.JsonObject

/** What the backup screen shows. */
data class BackupUiState(
    val glasses: GlassesState,
    val settings: SettingsState,
    val last: Long?,
    val restoring: Pair<Int, Int>?,
    val restored: Result<RestoredBackup>?,
)

@HiltViewModel
class BackupViewModel @Inject constructor(private val backups: BackupRepository, private val connection: GlassesRepository, private val settings: GlassesSettingsRepository) : ViewModel() {
    val state: StateFlow<BackupUiState> = uiState(connection.state, settings.state, backups.last, backups.restoring, backups.restored) {
        BackupUiState(connection.state.value, settings.state.value, backups.last.value, backups.restoring.value, backups.restored.value)
    }

    suspend fun saveEncrypted(uri: String, passphrase: CharArray) = backups.saveEncrypted(uri, passphrase)

    suspend fun save(uri: String) = backups.save(uri)

    suspend fun read(uri: String) = backups.read(uri)

    suspend fun decrypt(envelope: JsonObject, passphrase: CharArray) = backups.decrypt(envelope, passphrase)

    fun startRestore(backup: JsonObject, encrypted: Boolean = false) = backups.startRestore(backup, encrypted)
}
