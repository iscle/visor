package com.macedonga.visor.data.assistant.svc15

import java.io.ByteArrayOutputStream
import java.util.concurrent.ConcurrentHashMap

/**
 * Segmented messages being put back together, by id: 1002 opens one, 1003 carries its pieces. As in the Meta app, one
 * still open 5 s after its header is dropped once the next piece of any has come.
 */
internal class Segments(private val clock: () -> Long = System::currentTimeMillis) {
    private class Open(val type: Int, val size: Int, val at: Long) {
        val bytes = ByteArrayOutputStream()
    }

    /** What a piece made of its message. */
    sealed interface Piece {
        /** The last piece: the whole message, as its own type. */
        class Whole(val type: Int, val bytes: ByteArray) : Piece

        /** The last piece, but the message is not the size its header said. */
        class Truncated(val got: Int, val size: Int) : Piece

        /** More are to come. */
        data object More : Piece

        /** No header for it, or its header is too old. */
        data object Unknown : Piece
    }

    private val open = ConcurrentHashMap<String, Open>()

    /** A header [id] for a message of [type] and [size] bytes; false when one with that id is open already. */
    fun header(id: String, type: Int, size: Int): Boolean = open.putIfAbsent(id, Open(type, size, clock())) == null

    fun piece(id: String, bytes: ByteArray, last: Boolean): Piece {
        val message = open[id]
        val piece = when {
            message == null -> Piece.Unknown
            !last -> Piece.More.also { synchronized(message) { message.bytes.write(bytes) } }
            else -> {
                open.remove(id)
                val whole = synchronized(message) { message.bytes.write(bytes); message.bytes.toByteArray() }
                if (whole.size == message.size) Piece.Whole(message.type, whole) else Piece.Truncated(whole.size, message.size)
            }
        }
        val old = clock() - MAX_AGE_MS
        open.entries.removeIf { it.value.at < old }
        return piece
    }

    companion object {
        private const val MAX_AGE_MS = 5_000L
    }
}
