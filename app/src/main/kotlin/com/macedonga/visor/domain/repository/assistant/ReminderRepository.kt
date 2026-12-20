package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.Reminder
import com.macedonga.visor.domain.model.assistant.ReminderSync
import kotlinx.coroutines.flow.StateFlow

/** Reminders: kept on the phone, rung by the phone and the glasses, with a copy on Meta's server when [onMeta]. */
interface ReminderRepository {
    /** Every reminder not deleted, the next to ring first and those without a time or done after. */
    val reminders: StateFlow<List<Reminder>>
    val onMeta: StateFlow<Boolean>
    val sync: StateFlow<ReminderSync>

    fun add(title: String, at: Long?): Reminder
    fun edit(id: String, title: String, at: Long?)
    fun setDone(id: String, done: Boolean)
    fun delete(id: String)
    fun setOnMeta(on: Boolean)

    /** Android lets the reminders ring on the minute; otherwise they may come a few minutes late. */
    fun exact(): Boolean
}
