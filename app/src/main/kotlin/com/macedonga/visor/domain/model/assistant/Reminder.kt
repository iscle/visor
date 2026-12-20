package com.macedonga.visor.domain.model.assistant

import kotlinx.serialization.Serializable

/**
 * A reminder, as Meta keeps one: its [id] is ours, and Meta's copy and the glasses' TAR take it too. [at] is when it
 * rings by the wall clock, null for one with no time.
 */
@Serializable
data class Reminder(
    val id: String,
    val title: String,
    val at: Long? = null,
    val createdAt: Long,
    val modifiedAt: Long,
    val done: Boolean = false,
    val dismissedAt: Long? = null,
    // Meta's copy: whether it was made there, and whether it still lacks a change. A deleted one waits for its delete.
    val onMeta: Boolean = false,
    val unsent: Boolean = false,
    val deleted: Boolean = false,
    // Counts the changes Meta's copy has to get: what Meta took is known by it, not by the clock.
    val rev: Int = 0,
    val refused: Int = 0,
) {
    /** Still to ring: not done, not deleted, with a time to come. */
    fun ahead(now: Long): Boolean = !done && !deleted && at != null && at > now
}

/** What became of a reminder's trip to Meta. */
enum class ReminderSync { OFF, SAVED, WAITING, NO_ACCOUNT }
