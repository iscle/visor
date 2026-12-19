package com.macedonga.visor.data.glasses.transport

import com.macedonga.visor.domain.model.glasses.ConnectFailure
import java.io.IOException

/** The byte pipe under AirShield. */
interface Transport {

    /** Open the link. Throws [TransportConnectException] with a reason if it will not open. */
    suspend fun connect()

    /** Send one SDU. */
    suspend fun send(frame: ByteArray)

    /** Return exactly one SDU. Blocks until a whole one arrives. */
    suspend fun receive(): ByteArray

    /** Close the link, and end any read waiting on it. Safe to call twice. */
    fun close()

    /** The handshake is done: a leading bit 7 now starts a COMMAND frame, not a bare DataX message. */
    fun handshakeDone() {}
}

/** The peer closed the link, or this end did. */
class TransportClosedException(message: String, cause: Throwable? = null) :
    IOException(message, cause)

/** The link would not open, and [failure] says what a person could do about it. */
class TransportConnectException(
    val failure: ConnectFailure,
    message: String,
    cause: Throwable? = null,
) : IOException(message, cause)
