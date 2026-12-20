package com.macedonga.visor.json

import java.io.BufferedInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64
import java.util.Collections
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** A server on 127.0.0.1 for what OkHttp reaches: plain HTTP, event streams and WebSockets. One thread a connection. */
class LocalServer(private val answer: (Request) -> Reply) : AutoCloseable {
    class Request(val method: String, val path: String, val headers: Map<String, String>, val body: String) {
        fun header(name: String) = headers[name.lowercase()]
        override fun toString() = "$method $path"
    }

    /** [stream] keeps the connection open and writes to it; without one, [body] is the whole answer. */
    class Reply(
        val code: Int = 200, val body: String = "", val type: String? = "application/json", val headers: Map<String, String> = emptyMap(),
        val stream: ((OutputStream) -> Unit)? = null,
    )

    private val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
    private val open = Collections.synchronizedSet(HashSet<Socket>())
    val requests: MutableList<Request> = Collections.synchronizedList(ArrayList())
    val sockets = LinkedBlockingQueue<Ws>()
    val url = "http://127.0.0.1:${server.localPort}"

    init {
        thread(isDaemon = true, name = "local-server") {
            while (true) {
                val s = runCatching { server.accept() }.getOrNull() ?: break
                open += s
                thread(isDaemon = true, name = "local-server-connection") { runCatching { serve(s) }; open -= s; runCatching { s.close() } }
            }
        }
    }

    /** The next WebSocket a client opened. */
    fun socket(): Ws = checkNotNull(sockets.poll(WAIT_S, TimeUnit.SECONDS)) { "no WebSocket came" }

    private fun serve(s: Socket) {
        val input = BufferedInputStream(s.getInputStream())
        val out = s.getOutputStream()
        while (true) {
            val (method, path) = (line(input) ?: return).split(' ')
            val headers = HashMap<String, String>()
            while (true) {
                val l = line(input)?.takeIf { it.isNotEmpty() } ?: break
                headers[l.substringBefore(':').trim().lowercase()] = l.substringAfter(':').trim()
            }
            val body = ByteArray(headers["content-length"]?.toInt() ?: 0).also { var at = 0; while (at < it.size) at += input.read(it, at, it.size - at) }
            val request = Request(method, path, headers, body.decodeToString())
            requests += request
            headers["sec-websocket-key"]?.let { key ->
                val accept = Base64.getEncoder().encodeToString(MessageDigest.getInstance("SHA-1").digest((key + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").toByteArray()))
                out.write("HTTP/1.1 101 Switching Protocols\r\nUpgrade: websocket\r\nConnection: Upgrade\r\nSec-WebSocket-Accept: $accept\r\n\r\n".toByteArray())
                out.flush()
                return Ws(request, input, out).also(sockets::add).read()
            }
            val r = answer(request)
            val head = StringBuilder("HTTP/1.1 ${r.code} X\r\n")
            r.type?.let { head.append("Content-Type: $it\r\n") }
            r.headers.forEach { (k, v) -> head.append("$k: $v\r\n") }
            if (r.stream != null) {
                out.write((head.toString() + "Connection: close\r\n\r\n").toByteArray())
                out.flush()
                r.stream.invoke(out)
                return
            }
            val bytes = r.body.toByteArray()
            out.write((head.toString() + "Content-Length: ${bytes.size}\r\n\r\n").toByteArray())
            out.write(bytes)
            out.flush()
        }
    }

    private fun line(input: InputStream): String? {
        val b = StringBuilder()
        while (true) {
            when (val c = input.read()) {
                -1 -> return b.toString().ifEmpty { null }
                '\n'.code -> return b.toString().removeSuffix("\r")
                else -> b.append(c.toChar())
            }
        }
    }

    override fun close() {
        server.close()
        synchronized(open) { open.toList() }.forEach { runCatching { it.close() } }
    }

    /** The server's end of a WebSocket. */
    class Ws(val request: Request, private val input: InputStream, private val out: OutputStream) {
        private val got = LinkedBlockingQueue<String>()

        fun next(): String = checkNotNull(got.poll(WAIT_S, TimeUnit.SECONDS)) { "no message came" }

        /** Sends [text], as a binary message when [binary], the way Gemini does. */
        fun say(text: String, binary: Boolean = false) = frame(if (binary) 2 else 1, text.toByteArray())

        fun end() = frame(8, byteArrayOf(0x03, 0xE8.toByte()))

        private fun frame(op: Int, body: ByteArray) = synchronized(out) {
            out.write(0x80 or op)
            when {
                body.size < 126 -> out.write(body.size)
                body.size < 65_536 -> { out.write(126); out.write(body.size shr 8); out.write(body.size and 0xff) }
                else -> { out.write(127); for (i in 7 downTo 0) out.write((body.size.toLong() shr (8 * i)).toInt() and 0xff) }
            }
            out.write(body)
            out.flush()
        }

        fun read() {
            val message = java.io.ByteArrayOutputStream()
            while (true) {
                val first = input.read().takeIf { it >= 0 } ?: return
                var size = (input.read() and 0x7f).toLong()
                if (size == 126L) size = bytes(2).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }
                else if (size == 127L) size = bytes(8).fold(0L) { a, b -> (a shl 8) or (b.toLong() and 0xff) }
                val mask = bytes(4)
                val body = bytes(size.toInt()).also { for (i in it.indices) it[i] = (it[i].toInt() xor mask[i % 4].toInt()).toByte() }
                when (first and 0x0f) {
                    8 -> { runCatching { frame(8, body) }; return }
                    9 -> frame(10, body)
                    0, 1, 2 -> {
                        message.write(body)
                        if (first and 0x80 != 0) { got += message.toByteArray().decodeToString(); message.reset() }
                    }
                }
            }
        }

        private fun bytes(n: Int): ByteArray = ByteArray(n).also {
            var at = 0
            while (at < n) at += input.read(it, at, n - at).also { r -> if (r < 0) throw java.io.EOFException() }
        }
    }

    companion object {
        const val WAIT_S = 20L

        /** [messages] as one event stream, each in its own event. */
        fun events(vararg messages: String, headers: Map<String, String> = emptyMap()) =
            Reply(type = "text/event-stream; charset=utf-8", headers = headers, body = messages.joinToString("") { "event: message\ndata: $it\n\n" })
    }
}
