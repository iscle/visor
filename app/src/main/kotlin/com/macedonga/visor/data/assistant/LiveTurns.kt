package com.macedonga.visor.data.assistant

import com.macedonga.visor.data.assistant.api.ResponseItem
import com.macedonga.visor.domain.model.assistant.ToolAction
import java.util.UUID

/**
 * The turns of a [LiveModelSession] as the model's events build them, recorded in [playout] as they grow, and the
 * function calls the model asks for. No lock: only the session's owner touches it.
 */
internal class LiveTurns(
    private val playout: LivePlayout,
    /** What a new turn starts with as its photo. */
    private val newTurnPhoto: () -> ByteArray?,
) {
    private class TurnState(
        val id: String = UUID.randomUUID().toString(),
        val startedAt: Long = System.currentTimeMillis(),
        var photo: ByteArray? = null,
    ) {
        val question = StringBuilder()
        val answer = StringBuilder()
        val remembered = ArrayList<String>()
        val actions = ArrayList<ToolAction>()
        var lastItemId = ""
        var itemStart = 0
        var audioSent = false
        var done = false
    }

    class CallSpec(val id: String, val name: String, val arguments: String)

    private var currentTurn: TurnState? = null
    private var carryByte = -1
    private val pendingCalls = LinkedHashMap<String, CallSpec>()
    private val handledCallIds = HashSet<String>()

    val currentId: String? get() = currentTurn?.id

    fun isFreshUserTurn(): Boolean {
        val t = currentTurn
        return t == null || t.done || t.audioSent
    }

    fun startNewUserTurn() {
        carryByte = -1
        val cur = currentTurn
        if (cur == null || cur.done || cur.audioSent || cur.answer.isNotEmpty() || cur.actions.isNotEmpty()) {
            currentTurn = TurnState(photo = newTurnPhoto())
        }
    }

    fun appendUser(text: String, replace: Boolean, itemId: String = "") {
        val cur = currentTurn
        val turn = when {
            cur == null -> TurnState(photo = newTurnPhoto()).also { currentTurn = it }
            // An async completed transcript arriving right after a fast answer fills that turn's question.
            replace && cur.question.isEmpty() -> cur
            cur.done -> TurnState(photo = newTurnPhoto()).also { currentTurn = it }
            else -> cur
        }
        if (itemId.isNotEmpty() && itemId != turn.lastItemId) {
            if (turn.question.isNotEmpty() && !turn.question.endsWith(' ')) turn.question.append(' ')
            turn.lastItemId = itemId
            turn.itemStart = turn.question.length
        }
        if (replace) {
            turn.question.setLength(turn.itemStart)
            turn.question.append(text)
        } else {
            turn.question.append(text)
        }
        sync(turn)
    }

    fun appendAssistant(text: String, replace: Boolean) {
        val turn = ensureTurn()
        if (replace) {
            if (turn.answer.isEmpty()) turn.answer.append(text)
        } else {
            turn.answer.append(text)
        }
        sync(turn)
    }

    /** The model's 16-bit PCM, an odd byte held for the next delta. */
    fun pushPcm(raw: ByteArray, rate: Int) {
        if (raw.isEmpty()) return
        val combined = if (carryByte >= 0) {
            ByteArray(raw.size + 1).also {
                it[0] = carryByte.toByte()
                System.arraycopy(raw, 0, it, 1, raw.size)
            }
        } else raw
        val even = combined.size and 1.inv()
        carryByte = if (combined.size > even) combined[even].toInt() and 0xFF else -1
        if (even == 0) return
        val samples = combined.toPcm(even)
        val turn = ensureTurn()
        turn.audioSent = true
        sync(turn)
        playout.pushAudio(turn.id, samples, rate, turn.question.toString().trim(), turn.answer.toString().trim())
    }

    fun finish() {
        carryByte = -1
        val turn = currentTurn ?: return
        turn.done = true
        sync(turn)
        playout.finishAudio(turn.id)
    }

    fun interrupt() {
        carryByte = -1
        val cur = currentTurn
        if (cur != null && (cur.audioSent || cur.answer.isNotEmpty() || cur.actions.isNotEmpty())) {
            cur.done = true
        }
        playout.interrupt()
    }

    fun record(outcome: LiveToolOutcome) {
        val turn = ensureTurn()
        if (outcome.photo != null) turn.photo = outcome.photo
        turn.remembered += outcome.remembered
        turn.actions += outcome.actions
        sync(turn)
    }

    /** The camera frame sent with the wearer's words, unless the turn has one. */
    fun seen(jpeg: ByteArray) {
        val turn = ensureTurn()
        if (turn.photo == null) turn.photo = jpeg
        sync(turn)
    }

    fun collect(item: ResponseItem) {
        if (item.type != "function_call") return
        val callId = item.callId.ifEmpty { item.id }
        if (callId.isEmpty() || item.name.isEmpty()) return
        call(callId, item.name, item.arguments)
    }

    fun call(callId: String, name: String, arguments: String) {
        if (callId !in handledCallIds) pendingCalls[callId] = CallSpec(callId, name, arguments)
    }

    /** The calls asked for and not yet run, each once. */
    fun drainCalls(): List<CallSpec> {
        if (pendingCalls.isEmpty()) return emptyList()
        val list = pendingCalls.values.toList()
        pendingCalls.clear()
        list.forEach { handledCallIds += it.id }
        return list
    }

    private fun ensureTurn(): TurnState {
        val cur = currentTurn
        if (cur != null && !cur.done) return cur
        return TurnState(photo = newTurnPhoto()).also { currentTurn = it }
    }

    private fun sync(turn: TurnState) {
        val q = turn.question.toString().trim()
        val a = turn.answer.toString().trim()
        if (q.isEmpty() && a.isEmpty() && turn.actions.isEmpty() && !turn.audioSent) return
        playout.recordTurn(
            turnId = turn.id,
            startedAt = turn.startedAt,
            question = q.ifEmpty { "…" },
            answer = a,
            photo = turn.photo,
            remembered = turn.remembered.toList(),
            actions = turn.actions.toList(),
        )
    }
}
