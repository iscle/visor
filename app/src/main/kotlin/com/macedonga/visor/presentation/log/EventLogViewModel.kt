package com.macedonga.visor.presentation.log

import android.net.Uri
import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.repository.log.EventLogRepository
import com.macedonga.visor.domain.repository.log.LogExportRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.flow.StateFlow

/** What the event log shows. */
data class EventLogUiState(val lines: List<String>)

@HiltViewModel
class EventLogViewModel @Inject constructor(
    private val log: EventLogRepository,
    private val export: LogExportRepository,
) : ViewModel() {
    val state: StateFlow<EventLogUiState> = uiState(log.lines) { EventLogUiState(log.lines.value) }

    /** What the log came from, for the message it is shared with. */
    fun head(): String = export.head()

    /** The log as a file for mail or chat, with the last Meta login's Bloks trace: every call, request and failure of it. */
    suspend fun file(): File = export.file()

    /** The log into the file the save window made. */
    suspend fun save(uri: Uri) = export.save(uri.toString())

    fun note(text: String) = log.add(text)

    fun clear() = log.clear()
}
