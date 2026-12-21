package com.macedonga.visor.data.http

import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.prepareRequest
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.request.url
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.content.ByteArrayContent
import java.io.IOException
import java.net.MalformedURLException
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

// Ktor's requests as the app makes them, over [Http.ktor].

/**
 * A request of [method] to [url] with these [headers], waiting [connectMs] to connect and [readMs] between two reads or
 * writes. A [body] is a form unless the headers say otherwise. The whole answer is read before it returns.
 */
suspend fun HttpClient.send(
    url: String,
    connectMs: Long,
    readMs: Long,
    headers: Map<String, String> = emptyMap(),
    body: ByteArray? = null,
    method: HttpMethod = if (body == null) HttpMethod.Get else HttpMethod.Post,
): HttpResponse = request { ask(url, connectMs, readMs, headers, body, method) }

/** [send] whose answer [take] reads as it comes, from its body's channel; the answer is let go of after. */
suspend fun <T> HttpClient.stream(
    url: String,
    connectMs: Long,
    readMs: Long,
    headers: Map<String, String> = emptyMap(),
    take: suspend (HttpResponse) -> T,
): T = prepareRequest { ask(url, connectMs, readMs, headers) }.execute(take)

/** The body of a 200 answer to a GET of [url], waiting [timeoutMs] each to connect and to read; throws on any other. */
suspend fun HttpClient.fetchText(url: String, timeoutMs: Long, headers: Map<String, String> = emptyMap()): String {
    val answer = send(url, timeoutMs, timeoutMs, headers)
    if (answer.status.value != 200) throw IOException("${answer.call.request.url.host} answered ${answer.status.value}")
    return answer.text()
}

/** What [send] sets, for a request whose answer is read as it comes. */
fun HttpRequestBuilder.ask(
    url: String,
    connectMs: Long,
    readMs: Long,
    headers: Map<String, String> = emptyMap(),
    body: ByteArray? = null,
    method: HttpMethod = if (body == null) HttpMethod.Get else HttpMethod.Post,
) {
    // Ktor would take "nonsense" for a path on localhost.
    url(url.toHttpUrlOrNull()?.toString() ?: throw MalformedURLException("not a web address"))
    this.method = method
    timeout {
        connectTimeoutMillis = connectMs
        socketTimeoutMillis = readMs
    }
    var type: String? = null
    for ((name, given) in headers) {
        val value = given.trim()
        require(value.none { it < ' ' && it != '\t' || it == '\u007f' }) { "a control character in $name" }
        // OkHttp would refuse it later, with an error no caller expects: a key typed with an accent, say.
        if (value.any { it > '~' }) throw IOException("$name holds a character a header cannot carry")
        when {
            name.equals(HttpHeaders.ContentType, ignoreCase = true) -> type = value
            name.equals(HttpHeaders.ContentLength, ignoreCase = true) -> Unit
            else -> this.headers[name] = value
        }
    }
    if (body != null) {
        val contentType = type?.let { runCatching { ContentType.parse(it) }.getOrNull() ?: throw IOException("not a content type: $it") }
        setBody(ByteArrayContent(body, contentType ?: ContentType.Application.FormUrlEncoded))
    }
}

/** The body as UTF-8, whatever it says it is; a redirect not followed has none worth showing. */
suspend fun HttpResponse.text(): String = if (status.value in 300..399) "" else bodyAsBytes().decodeToString()
