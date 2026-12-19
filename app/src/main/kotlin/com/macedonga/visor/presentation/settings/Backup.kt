package com.macedonga.visor.presentation.settings

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.macedonga.visor.R
import com.macedonga.visor.domain.model.backup.BackupFile
import com.macedonga.visor.domain.model.backup.MIN_PASSPHRASE_LENGTH
import com.macedonga.visor.domain.model.backup.WrongPassphraseException
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.backup.BackupRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.domain.repository.settings.SettingsRepository
import com.macedonga.visor.presentation.settings.components.ActionPill
import com.macedonga.visor.presentation.settings.components.ConfirmSheet
import com.macedonga.visor.presentation.settings.components.Footnote
import com.macedonga.visor.presentation.settings.components.Rows
import com.macedonga.visor.presentation.settings.components.SIDE
import com.macedonga.visor.presentation.settings.components.SettingsPage
import com.macedonga.visor.presentation.settings.components.SheetAnswers
import com.macedonga.visor.presentation.settings.components.SheetBody
import com.macedonga.visor.presentation.settings.components.SheetField
import com.macedonga.visor.presentation.settings.components.SheetTitle
import com.macedonga.visor.presentation.settings.components.ToggleRow
import com.macedonga.visor.presentation.settings.components.ValueRow
import com.macedonga.visor.presentation.settings.components.VisorSheet
import com.macedonga.visor.presentation.settings.components.WidePill
import com.macedonga.visor.presentation.theme.Visor
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.Instant
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import org.json.JSONObject

@HiltViewModel
class BackupModel @Inject constructor(val backups: BackupRepository, val connection: GlassesRepository, val settings: SettingsRepository) : ViewModel()

/** A backup waiting for the person's confirmation before restore starts. */
private data class PendingRestore(val data: JSONObject, val encrypted: Boolean)

/** Save every setting to a file, or put a saved file back. */
@Composable
fun BackupScreen(
    onboarding: Boolean = false,
    onContinue: () -> Unit = {},
    model: BackupModel = hiltViewModel(),
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    val glasses by model.connection.state.collectAsStateWithLifecycle()
    val settings by model.settings.state.collectAsStateWithLifecycle()
    val last by model.backups.last.collectAsStateWithLifecycle()
    val restoring by model.backups.restoring.collectAsStateWithLifecycle()
    val restored by model.backups.restored.collectAsStateWithLifecycle()
    // Off every time this page opens so keys are never exported by accident.
    var includeKeys by remember { mutableStateOf(false) }
    var showKeysWarning by remember { mutableStateOf(false) }
    var askingCreatePassphrase by remember { mutableStateOf(false) }
    var pendingSavePassphrase by remember { mutableStateOf<CharArray?>(null) }
    var locked by remember { mutableStateOf<BackupFile.Encrypted?>(null) }
    var pending by remember { mutableStateOf<PendingRestore?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var saving by remember { mutableStateOf(false) }
    val ready = glasses.link == LinkState.READY
    val busy = restoring != null
    val steps = restoring?.takeIf { it.second > 0 }?.let { (done, total) -> stringResource(R.string.backup_restoring, done, total) }
    // The last restore's outcome, until this page says something newer.
    val outcome = restored?.takeIf { !busy && problem == null }
    val done = outcome?.getOrNull()

    DisposableEffect(Unit) {
        onDispose {
            pendingSavePassphrase?.fill('\u0000')
            pendingSavePassphrase = null
        }
    }

    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        val passphrase = pendingSavePassphrase
        pendingSavePassphrase = null
        if (uri == null) {
            passphrase?.fill('\u0000')
            return@rememberLauncherForActivityResult
        }
        scope.launch {
            saving = true
            try {
                if (passphrase != null) {
                    model.backups.saveEncrypted(uri.toString(), passphrase)
                    includeKeys = false
                } else {
                    model.backups.save(uri.toString())
                }
                problem = null
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                problem = resources.getString(R.string.backup_save_failed)
            } finally {
                passphrase?.fill('\u0000')
                saving = false
            }
        }
    }
    val openFile = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) scope.launch {
            val file = try {
                model.backups.read(uri.toString())
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                null
            }
            when (file) {
                is BackupFile.Plain -> {
                    problem = null
                    pending = PendingRestore(file.data, encrypted = false)
                }
                is BackupFile.Encrypted -> {
                    problem = null
                    locked = file
                }
                null -> problem = resources.getString(R.string.backup_not_ours)
            }
        }
    }

    SettingsPage(stringResource(R.string.backup_title), light = 0.35f) {
        item(key = "save") {
            Column {
                Rows(
                    {
                        ToggleRow(
                            stringResource(R.string.backup_include_keys),
                            on = includeKeys,
                            onChange = { on ->
                                if (on) showKeysWarning = true else includeKeys = false
                            },
                            locked = saving,
                        )
                    },
                    {
                        ValueRow(
                            stringResource(R.string.backup_save),
                            when {
                                includeKeys -> stringResource(R.string.backup_encrypted)
                                settings.readAt == null -> stringResource(R.string.backup_visor_only)
                                else -> null
                            },
                            onClick = if (saving) null else ({
                                if (includeKeys) {
                                    askingCreatePassphrase = true
                                } else {
                                    create.launch("visor-settings-${LocalDate.now()}.json")
                                }
                            }),
                            busy = saving,
                            sub = last?.let { stringResource(R.string.backup_sum_last, dateWords(it)) } ?: stringResource(R.string.backup_sum_never),
                        )
                    },
                    {
                        ValueRow(
                            stringResource(R.string.backup_restore), null,
                            onClick = if (busy) null else ({ openFile.launch(arrayOf("application/json", "text/plain", "*/*")) }),
                            sub = when {
                                busy -> steps
                                done?.credentialsRestored == true -> stringResource(R.string.backup_restored_with_keys)
                                done?.notWritten == 0 -> stringResource(R.string.backup_restored)
                                else -> null
                            },
                            busy = busy,
                        )
                    },
                )
            }
        }
        item(key = "state") {
            Column {
                problem?.let { Footnote(it, color = Visor.colors.signal) }
                if (done != null && done.notWritten > 0) Footnote(pluralStringResource(R.plurals.backup_settings_not_restored, done.notWritten, done.notWritten), color = Visor.colors.signal)
                if (done != null && !done.voiceChecked) Footnote(stringResource(R.string.language_recognition_unknown), color = Visor.colors.signal)
                if (outcome?.isFailure == true) Footnote(stringResource(R.string.backup_restore_failed), color = Visor.colors.signal)
                if (done != null && done.identitiesRestored > 0 && !ready) {
                    Footnote(stringResource(R.string.backup_restored_pair_hint))
                }
                if (onboarding && done != null && done.identitiesRestored > 0) {
                    Spacer(Modifier.height(16.dp))
                    WidePill(stringResource(R.string.onboard_continue), onContinue, Modifier.fillMaxWidth().padding(horizontal = SIDE))
                }
            }
        }
    }

    if (showKeysWarning) {
        KeysWarningSheet(
            onConfirm = {
                showKeysWarning = false
                includeKeys = true
            },
            onDismiss = { showKeysWarning = false },
        )
    }

    if (askingCreatePassphrase) {
        PassphraseCreateSheet(
            onConfirm = { passphrase ->
                askingCreatePassphrase = false
                pendingSavePassphrase?.fill('\u0000')
                pendingSavePassphrase = passphrase
                create.launch("visor-backup-${LocalDate.now()}.json")
            },
            onDismiss = { askingCreatePassphrase = false },
        )
    }

    locked?.let { file ->
        PassphraseUnlockSheet(
            savedAt = file.savedAt,
            onUnlock = { passphrase -> model.backups.decrypt(file.envelope, passphrase) },
            onUnlocked = { data ->
                locked = null
                pending = PendingRestore(data, encrypted = true)
            },
            onDismiss = { locked = null },
        )
    }

    pending?.let { item ->
        val backup = item.data
        val count = backup.optJSONObject("glasses")?.length() ?: 0
        val pairsCount = if (item.encrypted) backup.optJSONObject("credentials")?.optJSONArray("identities")?.length() ?: 0 else 0
        val savedAt = runCatching { Instant.parse(backup.optString("saved")).toEpochMilli() }.getOrNull()
        val text = if (!item.encrypted) {
            when {
                count == 0 -> null
                ready -> stringResource(R.string.backup_restore_text, count)
                else -> stringResource(R.string.backup_restore_away, count)
            }
        } else {
            val parts = mutableListOf<String>()
            parts += if (pairsCount > 0) {
                pluralStringResource(R.plurals.backup_restore_keys_pairs, pairsCount, pairsCount)
            } else {
                stringResource(R.string.backup_restore_keys_only)
            }
            if (count > 0) {
                parts += if (ready) stringResource(R.string.backup_restore_text, count) else stringResource(R.string.backup_restore_away, count)
            }
            parts.joinToString("\n\n")
        }
        ConfirmSheet(
            savedAt?.let { stringResource(R.string.backup_restore_title, dateWords(it)) } ?: stringResource(R.string.backup_restore),
            text,
            stringResource(R.string.backup_restore),
            onConfirm = {
                problem = null
                model.backups.startRestore(backup, encrypted = item.encrypted)
            },
            onDismiss = { pending = null },
        )
    }
}

/** Warning interstitial shown before enabling credential export. */
@Composable
private fun KeysWarningSheet(onConfirm: () -> Unit, onDismiss: () -> Unit) {
    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(stringResource(R.string.backup_keys_warn_title), stringResource(R.string.backup_keys_warn_intro))
            Column(Modifier.padding(horizontal = SIDE).padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(stringResource(R.string.backup_keys_warn_items), style = Visor.type.body, color = Visor.colors.textPrimary)
                Text(stringResource(R.string.backup_keys_warn_risk), style = Visor.type.body, color = Visor.colors.signal)
            }
        }
        SheetAnswers(
            answer = stringResource(R.string.backup_keys_warn_confirm),
            onAnswer = onConfirm,
            back = stringResource(R.string.cancel),
            onBack = onDismiss,
        )
    }
}

/** Prompts for a new passphrase and confirmation before encrypting a backup with credentials. */
@Composable
private fun PassphraseCreateSheet(onConfirm: (CharArray) -> Unit, onDismiss: () -> Unit) {
    var passphrase by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    val tooShort = passphrase.isNotEmpty() && passphrase.length < MIN_PASSPHRASE_LENGTH
    val mismatch = confirm.isNotEmpty() && passphrase != confirm
    val valid = passphrase.length >= MIN_PASSPHRASE_LENGTH && passphrase == confirm

    VisorSheet(onDismiss) {
        SheetBody {
            SheetTitle(stringResource(R.string.backup_encrypt_title), stringResource(R.string.backup_encrypt_text))
            SheetField(
                value = passphrase,
                onValue = { passphrase = it },
                hint = stringResource(R.string.backup_passphrase_hint, MIN_PASSPHRASE_LENGTH),
                secret = !reveal,
                keyboard = KeyboardType.Password,
                focus = true,
            )
            Spacer(Modifier.height(10.dp))
            SheetField(
                value = confirm,
                onValue = { confirm = it },
                hint = stringResource(R.string.backup_passphrase_confirm_hint),
                secret = !reveal,
                keyboard = KeyboardType.Password,
            )
            if (tooShort) {
                Footnote(stringResource(R.string.backup_passphrase_short, MIN_PASSPHRASE_LENGTH), color = Visor.colors.signal)
            } else if (mismatch) {
                Footnote(stringResource(R.string.backup_passphrase_mismatch), color = Visor.colors.signal)
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 10.dp)) {
                ActionPill(
                    stringResource(if (reveal) R.string.backup_hide_passphrase else R.string.backup_show_passphrase),
                    onClick = { reveal = !reveal },
                    quiet = true,
                )
            }
        }
        SheetAnswers(
            answer = stringResource(R.string.settings_save),
            onAnswer = { onConfirm(passphrase.toCharArray()) },
            back = stringResource(R.string.cancel),
            onBack = onDismiss,
            enabled = valid,
        )
    }
}

/** Prompts for the passphrase to unlock an encrypted backup file. */
@Composable
private fun PassphraseUnlockSheet(
    savedAt: Long?,
    onUnlock: suspend (CharArray) -> JSONObject,
    onUnlocked: (JSONObject) -> Unit,
    onDismiss: () -> Unit,
) {
    val resources = LocalResources.current
    val scope = rememberCoroutineScope()
    var passphrase by remember { mutableStateOf("") }
    var reveal by remember { mutableStateOf(false) }
    var unlocking by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    VisorSheet(onDismiss = { if (!unlocking) onDismiss() }) {
        SheetBody {
            SheetTitle(
                stringResource(R.string.backup_decrypt_title),
                savedAt?.let { stringResource(R.string.backup_decrypt_text_dated, dateWords(it)) } ?: stringResource(R.string.backup_decrypt_text),
            )
            SheetField(
                value = passphrase,
                onValue = {
                    passphrase = it
                    error = null
                },
                hint = stringResource(R.string.backup_passphrase_enter_hint),
                secret = !reveal,
                keyboard = KeyboardType.Password,
                focus = true,
            )
            error?.let { Footnote(it, color = Visor.colors.signal) }
            Row(Modifier.fillMaxWidth().padding(horizontal = SIDE, vertical = 10.dp)) {
                ActionPill(
                    stringResource(if (reveal) R.string.backup_hide_passphrase else R.string.backup_show_passphrase),
                    onClick = { reveal = !reveal },
                    quiet = true,
                    enabled = !unlocking,
                )
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = SIDE).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            WidePill(stringResource(R.string.cancel), onDismiss, Modifier.weight(1f), quiet = true, enabled = !unlocking)
            WidePill(
                stringResource(R.string.backup_unlock),
                onClick = {
                    scope.launch {
                        unlocking = true
                        error = null
                        try {
                            val data = onUnlock(passphrase.toCharArray())
                            onUnlocked(data)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (wrong: WrongPassphraseException) {
                            error = resources.getString(R.string.backup_wrong_passphrase)
                        } catch (invalid: Exception) {
                            error = resources.getString(R.string.backup_not_ours)
                        } finally {
                            unlocking = false
                        }
                    }
                },
                Modifier.weight(1f),
                enabled = passphrase.isNotEmpty(),
                busy = unlocking,
            )
        }
    }
}
