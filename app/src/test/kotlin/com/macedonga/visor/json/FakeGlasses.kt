package com.macedonga.visor.json

import com.macedonga.visor.data.glasses.protocol.HeaderFlags
import com.macedonga.visor.data.glasses.protocol.MessageInfo
import com.macedonga.visor.data.glasses.session.ChannelRegistry
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.SecureLink
import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.domain.util.Wire
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout

/** The glasses' end of a real link, both ends in memory: the app's services answer [ask] on [phone], and the answers come out of [next]. */
class FakeGlasses {
    private class Pipe(private val out: Channel<ByteArray>, private val from: Channel<ByteArray>) : Transport {
        override suspend fun connect() = Unit
        override suspend fun send(frame: ByteArray) = out.send(frame)
        override suspend fun receive() = from.receive()
        override fun close() = Unit
    }

    /** The app's end. */
    val phone: DataXConnection
    private val mine: DataXConnection

    init {
        val a = Channel<ByteArray>(Channel.UNLIMITED)
        val b = Channel<ByteArray>(Channel.UNLIMITED)
        val links = listOf(SecureLink(Pipe(a, b)), SecureLink(Pipe(b, a)))
        runBlocking { coroutineScope { links.map { async { it.open() } }.forEach { it.await() } } }
        phone = DataXConnection(links[0], ChannelRegistry())
        mine = DataXConnection(links[1], ChannelRegistry())
    }

    /** What the app sends next. */
    suspend fun next(): DataXMessage = withTimeout(20_000) { mine.receive() }

    companion object {
        const val CHANNEL = 0x8005

        fun message(service: Int, type: Int, payload: ByteArray, channel: Int = CHANNEL) =
            DataXMessage(MessageInfo(HeaderFlags(), payload.size, channel, service, type), payload)
    }
}

fun fields(bytes: ByteArray): Wire.Fields = Wire.parse(bytes)
fun Wire.Fields.text(field: Int): String = bytes(field).decodeToString()
