package com.macedonga.visor.presentation.reminders

import androidx.lifecycle.ViewModel
import com.macedonga.visor.domain.model.assistant.Reminder
import com.macedonga.visor.domain.model.assistant.ReminderSync
import com.macedonga.visor.domain.repository.assistant.ReminderRepository
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** What the reminders screen shows. */
data class RemindersUiState(val reminders: List<Reminder>, val onMeta: Boolean, val sync: ReminderSync)

@HiltViewModel
class RemindersViewModel @Inject constructor(private val reminders: ReminderRepository) : ViewModel() {
    val state: StateFlow<RemindersUiState> = uiState(reminders.reminders, reminders.onMeta, reminders.sync) {
        RemindersUiState(reminders.reminders.value, reminders.onMeta.value, reminders.sync.value)
    }

    /** A new one when [id] is null. */
    fun save(id: String?, title: String, at: Long?) {
        if (id == null) reminders.add(title, at) else reminders.edit(id, title, at)
    }

    fun setDone(id: String, done: Boolean) = reminders.setDone(id, done)

    fun delete(id: String) = reminders.delete(id)

    fun setOnMeta(on: Boolean) = reminders.setOnMeta(on)

    private val _exact = MutableStateFlow(reminders.exact())
    /** Android lets the reminders ring on the minute; read again each time the screen is back, as after Settings. */
    val exact: StateFlow<Boolean> = _exact.asStateFlow()

    fun refreshExact() {
        _exact.value = reminders.exact()
    }
}
