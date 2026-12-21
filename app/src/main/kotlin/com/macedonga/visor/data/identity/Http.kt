package com.macedonga.visor.data.identity

import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.within
import com.macedonga.visor.domain.login.HttpPost
import com.macedonga.visor.domain.login.HttpReply
import javax.inject.Inject
import javax.inject.Singleton
import okhttp3.OkHttpClient

/** Meta's own calls, as the Meta app makes them: 30 s to connect and to read. */
@Singleton
class OkHttpPost @Inject constructor(private val http: OkHttpClient) : HttpPost {

    override fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply =
        http.within(TIMEOUT_MS, TIMEOUT_MS).call(url, headers, body).execute().use { HttpReply(it.code, it.body.bytes()) }
}

private const val TIMEOUT_MS = 30_000L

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
