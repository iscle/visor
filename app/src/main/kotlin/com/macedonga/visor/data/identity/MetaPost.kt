package com.macedonga.visor.data.identity

import com.macedonga.visor.data.http.send
import com.macedonga.visor.domain.login.HttpPost
import com.macedonga.visor.domain.login.HttpReply
import io.ktor.client.HttpClient
import io.ktor.client.statement.bodyAsBytes
import java.io.ByteArrayOutputStream
import java.util.zip.GZIPOutputStream
import javax.inject.Inject
import javax.inject.Singleton

/** Meta's own calls, as the Meta app makes them: 30 s to connect and to read, under its user agent. */
@Singleton
class MetaPost(private val http: HttpClient, private val userAgent: () -> String) : HttpPost {
    @Inject
    constructor(http: HttpClient, agent: MetaUserAgent) : this(http, { agent.value })

    override suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply {
        val named = headers.keys.any { it.equals("User-Agent", ignoreCase = true) }
        val all = if (named) headers else headers + ("User-Agent" to userAgent())
        val answer = http.send(url, TIMEOUT_MS, TIMEOUT_MS, all, body)
        return HttpReply(answer.status.value, answer.bodyAsBytes())
    }
}

private const val TIMEOUT_MS = 30_000L

/** These bytes gzipped, as the Meta app sends its forms. */
fun ByteArray.gzipped(): ByteArray {
    val out = ByteArrayOutputStream()
    GZIPOutputStream(out).use { it.write(this) }
    return out.toByteArray()
}

/** Python's `urllib.parse.urlencode` of these fields, in insertion order. */
fun Map<String, String>.pyUrlencode(): String =
    entries.joinToString("&") { (key, value) -> pyQuotePlus(key) + "=" + pyQuotePlus(value) }

/** Python's `urllib.parse.quote_plus`, which `urlencode` applies to every key and value. */
private fun pyQuotePlus(value: String): String {
    val out = StringBuilder()
    for (byte in value.toByteArray(Charsets.UTF_8)) {
        val b = byte.toInt() and 0xFF
        val c = b.toChar()
        when {
            c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in "_.-~" -> out.append(c)
            c == ' ' -> out.append('+')
            else -> out.append('%').append(HEX[b shr 4]).append(HEX[b and 0x0F])
        }
    }
    return out.toString()
}

private const val HEX = "0123456789ABCDEF"
