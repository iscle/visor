package com.macedonga.visor.data.reminders

import com.macedonga.visor.data.assistant.ReminderTars
import com.macedonga.visor.data.assistant.Timers
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TAR
import com.macedonga.visor.data.proto.meta.smartglasses.tar.TARSourceApp
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tAR
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tARDateTrigger
import com.macedonga.visor.data.proto.meta.smartglasses.tar.tARSource
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.assistant.Reminder
import com.macedonga.visor.domain.model.assistant.ReminderSync
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.assistant.ReminderRepository
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/** What rings a reminder on the phone. */
interface ReminderBell {
    fun schedule(r: Reminder)
    fun exact(): Boolean

    /** Its alarm, and its notification if it shows. */
    fun cancel(id: String)
}

/**
 * The reminders. Each change rings on the phone at its time, goes to the glasses with their timers (svc53210, which
 * rings them there too) and, when [onMeta], to Meta's copy; what Meta has not taken is tried again on the next change.
 */
@Singleton
class DefaultReminderRepository @Inject constructor(
    private val connection: DefaultGlassesRepository,
    private val server: ReminderServer,
    private val bell: ReminderBell,
    private val timers: Timers,
    private val log: DefaultEventLogRepository,
    stores: Stores,
    scopes: CoroutineScopes,
) : ReminderRepository, ReminderTars {
    private val scope = scopes.serialIo("Reminders")
    private val kept = stores.part(Shelf.SETTINGS, "reminders", Kept())

    override val reminders: StateFlow<List<Reminder>> = kept.field { k -> k.list.filterNot { it.deleted }.sortedWith(ORDER) }
    override val onMeta: StateFlow<Boolean> = kept.field { it.onMeta }

    private val _sync = MutableStateFlow(if (kept.value.onMeta) ReminderSync.SAVED else ReminderSync.OFF)
    override val sync: StateFlow<ReminderSync> = _sync.asStateFlow()

    init {
        // Alarms do not outlive a restart of the phone.
        ring()
        scope.launch {
            // Every time: what was done or deleted meanwhile has to leave the glasses too.
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().drop(1).filter { it }.collect { toGlasses() }
        }
        send()
    }

    override fun add(title: String, at: Long?): Reminder {
        val now = System.currentTimeMillis()
        val r = Reminder(UUID.randomUUID().toString(), title.trim(), at, now, now, unsent = true, rev = 1)
        kept.update { it.copy(list = it.list + r) }
        changed(r)
        return r
    }

    // A time to come makes it ring again, done or not.
    override fun edit(id: String, title: String, at: Long?) = change(id) {
        it.copy(title = title.trim(), at = at, dismissedAt = null, done = it.done && (at == null || at <= System.currentTimeMillis()))
    }

    // Meta's app marks a reminder done in its RLDrive copy, which Visor does not reach: Meta's copy is not told.
    override fun setDone(id: String, done: Boolean) = change(id, toMeta = false) { it.copy(done = done) }

    override fun delete(id: String) = change(id) { it.copy(deleted = true) }

    override fun exact(): Boolean = bell.exact()

    /** Every alarm to come set again: after a restart, or once Android lets them ring on the minute. */
    fun ring() {
        val now = System.currentTimeMillis()
        kept.value.list.filter { it.ahead(now) }.forEach(bell::schedule)
    }

    override fun setOnMeta(on: Boolean) {
        kept.update { it.copy(onMeta = on) }
        _sync.value = if (on) ReminderSync.WAITING else ReminderSync.OFF
        send()
    }

    /** The reminder to show now that its alarm went, or null when it was done or let go meanwhile. */
    fun rang(id: String): Reminder? = kept.value.list.firstOrNull { it.id == id && !it.done && !it.deleted && it.dismissedAt == null }

    // As Meta's app: those due from a minute ago to a week ahead.
    override fun tars(now: Long): List<TAR> = kept.value.list.filter { r ->
        val at = r.at
        !r.done && !r.deleted && at != null && at in now - RECENT_MS..now + AHEAD_MS
    }.map(Reminder::toTar)

    // The glasses rang it and the wearer let it go: as in Meta's app, that stays on the phone.
    override fun dismissed(id: String) = change(id, toMeta = false) { it.copy(dismissedAt = System.currentTimeMillis()) }

    private fun change(id: String, toMeta: Boolean = true, edit: (Reminder) -> Reminder) {
        var changed: Reminder? = null
        kept.update { k ->
            k.copy(list = k.list.map { r ->
                if (r.id != id) r
                else edit(r).copy(modifiedAt = System.currentTimeMillis()).let { if (toMeta) it.copy(unsent = true, rev = r.rev + 1, refused = 0) else it }.also { changed = it }
            })
        }
        changed?.let { changed(it, toMeta) }
    }

    private fun changed(r: Reminder, toMeta: Boolean = true) {
        if (r.ahead(System.currentTimeMillis())) bell.schedule(r) else bell.cancel(r.id)
        toGlasses()
        if (toMeta) send()
    }

    private fun toGlasses() {
        if (connection.state.value.link == LinkState.READY) connection.submit { timers.sync(it) }
    }

    /** What Meta's copy lacks, in order, until it is all taken or Meta cannot be reached. */
    private fun send() {
        scope.launch {
            // Off, nothing goes; a deleted reminder Meta never had is gone at once.
            kept.update { k -> k.copy(list = k.list.filterNot { it.deleted && !it.onMeta }) }
            if (!kept.value.onMeta) return@launch
            if (!server.signedIn()) {
                _sync.value = ReminderSync.NO_ACCOUNT
                return@launch
            }
            for (r in kept.value.list.filter { it.unsent }) {
                val taken = try {
                    when {
                        r.deleted -> server.delete(listOf(r.id))
                        !r.onMeta -> server.create(r)
                        else -> server.update(r)
                    }
                } catch (e: Exception) {
                    log.add("Reminders: Meta could not be reached: ${e.message}")
                    _sync.value = ReminderSync.WAITING
                    return@launch
                }
                if (!taken) log.add("Reminders: Meta did not take \"${r.title}\"")
                kept.update { k ->
                    k.copy(list = k.list.mapNotNull { now ->
                        when {
                            now.id != r.id -> now
                            // Refused three times, it is let go: Meta keeps what it has.
                            !taken -> if (now.refused + 1 >= REFUSALS) now.copy(unsent = false, refused = 0).takeUnless { it.deleted }
                                else now.copy(refused = now.refused + 1)
                            // Made there it is, whatever changed meanwhile; a change made meanwhile still has to go.
                            now.rev != r.rev -> now.copy(onMeta = now.onMeta || !r.deleted)
                            now.deleted -> null
                            else -> now.copy(onMeta = true, unsent = false)
                        }
                    })
                }
            }
            _sync.value = if (kept.value.list.any { it.unsent }) ReminderSync.WAITING else ReminderSync.SAVED
            // Changed while this ran: once more.
            if (kept.value.list.any { it.unsent && it.refused == 0 }) send()
        }
    }

    @Serializable
    private data class Kept(val list: List<Reminder> = emptyList(), val onMeta: Boolean = true)

    private companion object {
        const val REFUSALS = 3
        const val RECENT_MS = 60_000L
        // Meta's server sets how far ahead; a week is Visor's pick.
        const val AHEAD_MS = 7 * 24 * 3_600_000L
        // The next to ring first, then those with no time, then those done or past, the newest first.
        val ORDER = compareBy<Reminder>({ if (it.done) 2 else if (it.at == null) 1 else 0 }, { if (it.done) -it.modifiedAt else it.at ?: -it.createdAt })
    }
}

/** [r] as the glasses keep a reminder, the way Meta's app hands them over. */
internal fun Reminder.toTar(): TAR = tAR {
    id = this@toTar.id
    type = TAR.Type.REMINDER
    createdTimestampMs = this@toTar.createdAt
    modifiedTimestampMs = this@toTar.modifiedAt
    source = tARSource { tarSourceApp = TARSourceApp.getDefaultInstance() }
    title = this@toTar.title
    this@toTar.dismissedAt?.let { dismissedTimestampMs = it }
    this@toTar.at?.let { date = tARDateTrigger { triggerTimestampMs = it } }
}
