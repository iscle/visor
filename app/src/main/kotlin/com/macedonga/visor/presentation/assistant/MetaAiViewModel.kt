package com.macedonga.visor.presentation.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.macedonga.visor.domain.model.assistant.AssistantConfig
import com.macedonga.visor.domain.model.assistant.AssistantPhase
import com.macedonga.visor.domain.model.assistant.DayLines
import com.macedonga.visor.domain.model.assistant.LiveAiPhase
import com.macedonga.visor.domain.model.assistant.Memory
import com.macedonga.visor.domain.model.assistant.TurnRecord
import com.macedonga.visor.domain.model.assistant.TurnSource
import com.macedonga.visor.domain.model.glasses.GlassesState
import com.macedonga.visor.domain.repository.assistant.AssistantConfigRepository
import com.macedonga.visor.domain.repository.assistant.AssistantRepository
import com.macedonga.visor.domain.repository.glasses.GlassesRepository
import com.macedonga.visor.util.STOP_TIMEOUT_MS
import com.macedonga.visor.util.uiState
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** One conversation as a day shows it: its turns of that day, in order. [startedOn] is set when it began on an earlier day. */
data class DiaryConversation(val id: String, val turns: List<TurnRecord>, val live: Boolean, val startedOn: LocalDate?)

/** One day: its lines, and its conversations, newest first. */
data class DiaryDay(val date: LocalDate, val lines: DayLines?, val conversations: List<DiaryConversation>) {
    val questions: Int get() = conversations.sumOf { it.turns.size }
    /** The photos the glasses took for its questions, in order; Live AI's frames stay in its block. */
    val photos: List<TurnRecord> get() = conversations.filterNot { it.live }.flatMap { it.turns }.filter { it.image.isNotEmpty() }.sortedBy { it.at }
}

/** What the Meta AI screen, its diary, a Live session and the memories show. */
data class MetaAiUiState(
    val turns: List<TurnRecord>,
    val config: AssistantConfig,
    val glasses: GlassesState,
    val phase: AssistantPhase,
    val livePhase: LiveAiPhase,
    val deleted: List<TurnRecord>,
    val asking: Set<String>,
    /** The diary by day, newest first. */
    val days: List<DiaryDay>,
    val memories: List<Memory>,
    /** A memory just forgotten, while it can still be brought back. */
    val forgotten: Memory?,
)

@HiltViewModel
class MetaAiViewModel @Inject constructor(
    private val assistant: AssistantRepository,
    private val connection: GlassesRepository,
    private val store: AssistantConfigRepository,
) : ViewModel() {

    private val diary = assistant.diary
    var speechPace: Float by assistant::speechPace
    private val turns: StateFlow<List<TurnRecord>> = diary.turns
    private val memories: StateFlow<List<Memory>> = diary.memories

    // Worked out away from the main thread.
    private val days: StateFlow<List<DiaryDay>> = combine(diary.turns, diary.lines, ::daysOf)
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(STOP_TIMEOUT_MS), daysOf(diary.turns.value, diary.lines.value))

    private val _deleted = MutableStateFlow<List<TurnRecord>>(emptyList())
    /** What was just deleted, while it can still be brought back. */
    private val deleted: StateFlow<List<TurnRecord>> = _deleted.asStateFlow()
    private var finishing: Job? = null

    private val _forgotten = MutableStateFlow<Memory?>(null)
    private val forgotten: StateFlow<Memory?> = _forgotten.asStateFlow()
    private var forgetting: Job? = null

    private val _asking = MutableStateFlow<Set<String>>(emptySet())
    /** Turns asked again from this page, waiting for their new answer however old they are. */
    private val asking: StateFlow<Set<String>> = _asking.asStateFlow()

    val state: StateFlow<MetaAiUiState> = uiState(
        turns,
        store.config,
        connection.state,
        assistant.phase,
        assistant.liveAiPhase,
        deleted,
        asking,
        days,
        memories,
        forgotten,
    ) {
        MetaAiUiState(
            turns = turns.value,
            config = store.config.value,
            glasses = connection.state.value,
            phase = assistant.phase.value,
            livePhase = assistant.liveAiPhase.value,
            deleted = deleted.value,
            asking = asking.value,
            days = days.value,
            memories = memories.value,
            forgotten = forgotten.value,
        )
    }

    // A Display asks it as its own turn; other glasses, or none, leave it to the app.
    fun ask(question: String, conversation: String?) =
        assistant.askOnDisplay(question, conversation) ?: assistant.askFromPhone(question, conversation)

    fun askAgain(id: String) {
        _asking.value += id
        assistant.askAgain(id)
    }

    fun writeLines(date: LocalDate) = assistant.writeLines(date)

    fun delete(ids: Set<String>) {
        finishDelete()
        val gone = diary.delete(ids)
        if (gone.isEmpty()) return
        _deleted.value = gone
        finishing = viewModelScope.launch {
            delay(UNDO_MS)
            finishDelete()
        }
    }

    fun undoDelete() {
        finishing?.cancel()
        diary.restore(_deleted.value)
        _deleted.value = emptyList()
    }

    /** The deletion stands: its photos go, and the days it touched are written again. */
    private fun finishDelete() {
        finishing?.cancel()
        val gone = _deleted.value
        if (gone.isEmpty()) return
        _deleted.value = emptyList()
        diary.forgetPhotos(gone)
        gone.map { it.date }.toSet().forEach(assistant::writeLines)
    }

    fun remember(text: String) {
        if (text.isNotBlank()) diary.remember(text)
    }

    fun forget(memory: Memory) {
        diary.forget(memory.id) ?: return
        _forgotten.value = memory
        forgetting?.cancel()
        forgetting = viewModelScope.launch {
            delay(UNDO_MS)
            _forgotten.value = null
        }
    }

    fun unforget() {
        forgetting?.cancel()
        _forgotten.value?.let(diary::restoreMemory)
        _forgotten.value = null
    }

    fun openConversation() = assistant.openConversation()

    override fun onCleared() = finishDelete()

    companion object {
        const val UNDO_MS = 5_000L

        fun daysOf(turns: List<TurnRecord>, lines: Map<LocalDate, DayLines>): List<DiaryDay> {
            val firstDay = HashMap<String, LocalDate>()
            for (t in turns) firstDay.putIfAbsent(t.conversation, t.date)
            return turns.groupBy { it.date }.toSortedMap(reverseOrder()).map { (date, list) ->
                val conversations = list.groupBy { it.conversation.ifEmpty { it.interactionId } }
                    .map { (id, ts) -> DiaryConversation(id, ts, ts.first().source == TurnSource.LIVE_AI, firstDay[id]?.takeIf { it != date }) }
                    .sortedByDescending { it.turns.last().at }
                DiaryDay(date, lines[date], conversations)
            }
        }
    }
}
