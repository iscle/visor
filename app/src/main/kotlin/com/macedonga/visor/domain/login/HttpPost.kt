package com.macedonga.visor.domain.login

/** A reply's status and body. */
class HttpReply(val status: Int, val body: ByteArray)

/** A POST; error statuses come back as replies, not exceptions. */
fun interface HttpPost {
    suspend fun post(url: String, headers: Map<String, String>, body: ByteArray): HttpReply
}
