package com.macedonga.visor.domain.repository.assistant

import com.macedonga.visor.domain.model.assistant.DayLines
import com.macedonga.visor.domain.model.assistant.Memory
import com.macedonga.visor.domain.model.assistant.TurnRecord
import java.time.LocalDate
import kotlinx.coroutines.flow.StateFlow

/** What was asked and answered, a page a day, and what the assistant was told to remember. */
interface DiaryRepository {
    /** Every turn, oldest first. */
    val turns: StateFlow<List<TurnRecord>>
    val lines: StateFlow<Map<LocalDate, DayLines>>
    val memories: StateFlow<List<Memory>>

    /** Takes [ids] out of the diary; their files stay until [forgetPhotos], so an Undo can bring them back whole. */
    fun delete(ids: Set<String>): List<TurnRecord>
    fun restore(turns: List<TurnRecord>)

    /** The photos and audio of turns deleted for good. */
    fun forgetPhotos(turns: List<TurnRecord>)
    fun remember(text: String): Memory
    fun forget(id: String): Memory?
    fun restoreMemory(memory: Memory)
}
