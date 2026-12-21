package com.macedonga.visor.data.internet

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.util.Base64
import com.google.protobuf.UnsafeByteOperations
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.http.call
import com.macedonga.visor.data.http.read
import com.macedonga.visor.data.http.within
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.wearable.companion.datafetcher.ImageScaleTransformation
import com.macedonga.visor.data.proto.meta.wearable.companion.datafetcher.ImageScaleTransformation.ImageFormat
import com.macedonga.visor.data.proto.meta.wearable.companion.datafetcher.RequestQuery
import com.macedonga.visor.data.proto.meta.wearable.companion.datafetcher.responseData
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.util.LooseString
import com.macedonga.visor.domain.util.VisorJson
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.DeflaterOutputStream
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.math.max
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.builtins.serializer
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient

/**
 * svc9000, the data fetcher: the Display's apps (Instagram, messaging, the prompter) ask the phone for a URL and get
 * its bytes back on the same channel, a ResponseData per chunk, then an OK status.
 * Plain http(s) streams; with an image transformation the whole image is scaled first. An `instagram://` link wraps a
 * web one: `target_url`, with `headers` (base64 JSON) inside it, and `bytes_to_skip`. `sgmessaging://` is message
 * media: `whatsapp` with `encrypted=true` is the encrypted file on a whatsapp.net host, which the Display decrypts;
 * `phone` is a content URI of the phone's own messages. Messenger's, Instagram's and plain WhatsApp media need those
 * apps' own logins and are refused, as are other schemes.
 */
@Singleton
class DataFetcher @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: DefaultEventLogRepository,
    private val requests: DefaultRequestLogRepository,
    private val http: OkHttpClient,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Fetch") { log.add("Fetch: failed: $it") }
    private val running = ConcurrentHashMap<Int, Job>()
    private val slots = Semaphore(PARALLEL)

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val channel = message.info.channelId
        if (message.info.flags.isClosed) {
            running.remove(channel)?.cancel()
            if (message.payload.isEmpty()) return
        }
        if (message.info.messageType != MT_REQUEST) return
        val query = runCatching { RequestQuery.parseFrom(message.payload) }.getOrNull() ?: return
        val reply = DataXConnection.mirror(channel)
        // Off the reader: a download must not hold up everything else on the link.
        val job = scope.launch(start = CoroutineStart.LAZY) {
            try {
                slots.withPermit { serve(query, reply, connection) }
            } finally {
                running.remove(channel, coroutineContext.job)
            }
        }
        running[channel] = job
        job.start()
    }

    private suspend fun serve(q: RequestQuery, reply: Int, mux: DataXConnection) {
        // The first transformation that is a scale.
        val scale = q.transformationsList.firstOrNull { it.hasImageScale() }?.imageScale
        val id = requests.start(q.url, q.requestSourceValue, options(q, scale))
        suspend fun refuse(why: String, failed: Boolean = true, code: Int = INTERNAL_ERROR) {
            requests.finish(id, why, failed)
            mux.sendStatus(reply, code)
        }

        var sent = 0L
        var resized = false
        val scheme = q.url.substringBefore(':').lowercase()
        val target = when (scheme) {
            "http", "https" -> Target(q.url, emptyMap(), 0)
            // Instagram's bare check, every few seconds; the Meta app turns it down the same way.
            "instagram" -> instagramTarget(q.url) ?: return refuse(
                "no target_url, turned down",
                failed = false
            )

            "sgmessaging" -> {
                val link = Uri.parse(q.url)
                val inner = link.getQueryParameter("uri")
                when (link.authority) {
                    "whatsapp" -> {
                        val host = inner?.let { runCatching { Uri.parse(it) }.getOrNull() }
                        if (link.getQueryParameter("encrypted") != "true" || host?.scheme != "https" || host.host?.endsWith(
                                ".whatsapp.net"
                            ) != true
                        ) {
                            return refuse("not served: needs WhatsApp's own login")
                        }
                        Target(inner, emptyMap(), 0)
                    }

                    "phone" -> {
                        if (inner == null) return refuse("no uri in the link")
                        val uri = Uri.parse(inner)
                        // Only the phone's own messages: never another provider or a file:// path into Visor's files.
                        if (uri.scheme != "content" || uri.authority !in MESSAGE_AUTHORITIES) return refuse(
                            "not a message file"
                        )
                        requests.rename(id, inner)
                        return servePhone(
                            uri,
                            link.getQueryParameter("mimeType").orEmpty(),
                            id,
                            reply,
                            mux
                        )
                    }

                    else -> return refuse("not served: needs ${link.authority}'s own login")
                }
            }

            else -> return refuse("not served: $scheme links", code = UNKNOWN_TYPE)
        }
        if (target.url != q.url) requests.rename(id, target.url)
        val chunk = (if (q.chunkSize > 0) q.chunkSize else DEFAULT_CHUNK).coerceAtMost(MAX_CHUNK)
        val call = runCatching {
            http.within(TIMEOUT_MS, TIMEOUT_MS).call(
                target.url,
                target.headers + if (target.skip > 0) mapOf("Range" to "bytes=${target.skip}-") else emptyMap()
            )
        }.getOrElse {
            log.add("Fetch: ${host(target.url)} failed: ${it.message}")
            return refuse("failed: ${it.message}")
        }
        try {
            call.read { response ->
                val code = response.code
                if (code !in 200..299) {
                    log.add("Fetch: ${host(target.url)} answered $code")
                    return@read refuse("HTTP $code")
                }
                if (scale == null) {
                    // From a byte on: a ranged answer says the whole length after its slash; a full one is skipped through.
                    val ranged = code == 206
                    val total =
                        if (ranged) response.header("Content-Range")?.substringAfterLast('/')
                            ?.toLongOrNull() ?: -1 else response.body.contentLength()
                    sent = stream(
                        response.body.byteStream(),
                        total,
                        chunk,
                        reply,
                        mux,
                        skip = if (ranged) 0 else target.skip
                    )
                } else {
                    var body = response.body.bytes()
                    scaled(body, scale)?.let { body = it; resized = true }
                    val compressed = q.useCompression
                    if (compressed) body = ByteArrayOutputStream().also { out ->
                        DeflaterOutputStream(out).use {
                            it.write(body)
                        }
                    }.toByteArray()
                    sendAll(mux, reply, body, chunk, compressed)
                    sent = body.size.toLong()
                }
                mux.sendStatus(reply, OK)
                requests.finish(
                    id,
                    "HTTP $code" + (if (resized) ", scaled" else "") + (if (scheme == "instagram") ", for instagram://" else ""),
                    failed = false,
                    bytes = sent
                )
            }
        } catch (error: CancellationException) {
            requests.finish(id, "cancelled", failed = false, bytes = sent)
            throw error
        } catch (error: Exception) {
            log.add("Fetch: ${host(target.url)} broke off: ${error.message}")
            requests.finish(id, "broke off: ${error.message}", failed = true, bytes = sent)
            runSuspendCatching { mux.sendStatus(reply, INTERNAL_ERROR) }
        }
    }

    /** A file of the phone's own messages: a video as its first frame, anything else as it is. */
    private suspend fun servePhone(
        uri: Uri,
        mime: String,
        id: Long,
        reply: Int,
        mux: DataXConnection
    ) {
        try {
            val sent = if (mime.startsWith("video/")) {
                val frame = MediaMetadataRetriever().run {
                    try {
                        setDataSource(context, uri)
                        getFrameAtTime(0)
                    } finally {
                        release()
                    }
                } ?: error("no frame in the video")
                val jpeg = ByteArrayOutputStream().also {
                    frame.compress(
                        Bitmap.CompressFormat.JPEG,
                        DEFAULT_QUALITY,
                        it
                    )
                }.toByteArray()
                sendAll(mux, reply, jpeg, DEFAULT_CHUNK, false)
                jpeg.size.toLong()
            } else {
                val input =
                    context.contentResolver.openInputStream(uri) ?: error("it could not be opened")
                stream(input, -1, DEFAULT_CHUNK, reply, mux)
            }
            mux.sendStatus(reply, OK)
            requests.finish(
                id,
                if (mime.startsWith("video/")) "first frame" else "read",
                failed = false,
                bytes = sent
            )
        } catch (error: CancellationException) {
            requests.finish(id, "cancelled", failed = false)
            throw error
        } catch (error: Exception) {
            requests.finish(id, "failed: ${error.message}", failed = true)
            runSuspendCatching { mux.sendStatus(reply, INTERNAL_ERROR) }
        }
    }

    /** The body as it comes after its first [skip] bytes, a chunk per message; how much went. */
    private suspend fun stream(
        input: InputStream,
        total: Long,
        chunk: Int,
        reply: Int,
        mux: DataXConnection,
        skip: Long = 0
    ): Long {
        var sent = 0L
        input.use {
            var left = skip
            while (left > 0) {
                val n = it.skip(left)
                if (n <= 0) break
                left -= n
            }
            val buffer = ByteArray(chunk)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = it.read(buffer)
                if (n < 0) break
                if (n > 0) {
                    send(mux, reply, buffer, 0, n, total, false)
                    sent += n
                }
            }
        }
        return sent
    }

    /** [size] bytes of [bytes] from [at], as one message. */
    private suspend fun send(
        mux: DataXConnection,
        reply: Int,
        bytes: ByteArray,
        at: Int,
        size: Int,
        total: Long,
        compressed: Boolean
    ) {
        val body = responseData {
            data = UnsafeByteOperations.unsafeWrap(bytes, at, size)
            this.isCompressed = compressed
            // An unknown length goes as 0.
            this.totalBytes = total.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        }
        mux.send(reply, body.toByteArray(), messageType = MT_REQUEST)
    }

    private suspend fun sendAll(
        mux: DataXConnection,
        reply: Int,
        body: ByteArray,
        chunk: Int,
        compressed: Boolean
    ) {
        for (at in body.indices step chunk) send(
            mux,
            reply,
            body,
            at,
            minOf(chunk, body.size - at),
            body.size.toLong(),
            compressed
        )
    }

    /** The image fitted to the asked size and format; null to send it as it came, also when that is no bigger. */
    private fun scaled(image: ByteArray, s: ImageScaleTransformation): ByteArray? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(image, 0, image.size, bounds)
        if (bounds.outWidth <= 0 || s.targetWidth <= 0 || s.targetHeight <= 0) return null
        var sample = 1
        while (bounds.outWidth / (sample * 2) >= s.targetWidth && bounds.outHeight / (sample * 2) >= s.targetHeight) sample *= 2
        val decoded = BitmapFactory.decodeByteArray(
            image,
            0,
            image.size,
            BitmapFactory.Options().apply { inSampleSize = sample }) ?: return null
        val (w, h) = if (s.maintainAspectRatio) {
            val k = minOf(
                s.targetWidth.toFloat() / decoded.width,
                s.targetHeight.toFloat() / decoded.height,
                1f
            )
            max(1, (decoded.width * k).roundToInt()) to max(1, (decoded.height * k).roundToInt())
        } else s.targetWidth to s.targetHeight
        val fitted =
            if (w == decoded.width && h == decoded.height) decoded else Bitmap.createScaledBitmap(
                decoded,
                w,
                h,
                true
            )
        val format = when (s.imageFormat) {
            ImageFormat.PNG -> Bitmap.CompressFormat.PNG
            ImageFormat.WEBP -> Bitmap.CompressFormat.WEBP_LOSSY
            else -> Bitmap.CompressFormat.JPEG
        }
        // From 0 to 1, with 0 for unset.
        val quality = if (s.compressionQuality > 0f) (s.compressionQuality * 100).roundToInt()
            .coerceIn(1, 100) else DEFAULT_QUALITY
        val out =
            ByteArrayOutputStream().also { fitted.compress(format, quality, it) }.toByteArray()
        return out.takeIf { it.size < image.size }
    }

    private fun host(url: String) = url.toHttpUrlOrNull()?.host ?: "?"

    /** What to fetch, the headers to send with it, and from which byte. */
    private class Target(val url: String, val headers: Map<String, String>, val skip: Long)

    private fun instagramTarget(link: String): Target? {
        val outer = runCatching { Uri.parse(link) }.getOrNull() ?: return null
        val inner = outer.getQueryParameter("target_url")?.takeIf { it.isNotEmpty() } ?: return null
        val skip = outer.getQueryParameter("bytes_to_skip")?.toLongOrNull() ?: 0
        val innerUri = Uri.parse(inner)
        val headers = innerUri.getQueryParameter("headers")?.let { encoded ->
            runCatching {
                val json = String(Base64.decode(encoded, Base64.NO_WRAP))
                // A null is no header.
                buildMap {
                    for ((k, v) in VisorJson.decodeFromString(
                        HEADERS,
                        json
                    )) if (v != null) put(k, v)
                }
            }.getOrNull()
        }.orEmpty()
        val url = if (innerUri.getQueryParameter("headers") == null) inner else {
            val rebuilt = innerUri.buildUpon().clearQuery()
            for (name in innerUri.queryParameterNames) if (name != "headers") innerUri.getQueryParameter(
                name
            )?.let { rebuilt.appendQueryParameter(name, it) }
            rebuilt.build().toString()
        }
        return Target(url, headers, skip)
    }

    /** What [q] asks for besides the URL, in words. */
    private fun options(q: RequestQuery, scale: ImageScaleTransformation?): String = listOfNotNull(
        scale?.let { s ->
            "${s.targetWidth}x${s.targetHeight} ${
                listOf(
                    "jpeg",
                    "png",
                    "webp"
                ).getOrElse(s.imageFormatValue) { "format ${s.imageFormatValue}" }
            }"
        },
        "zlib".takeIf { q.useCompression },
        "chunk ${q.chunkSize}".takeIf { q.chunkSize > 0 },
    ).joinToString(", ")

    companion object {
        const val SVC = 9000
        private const val MT_REQUEST = 0
        private const val OK = 0
        private const val INTERNAL_ERROR = 0xC004
        private const val UNKNOWN_TYPE = 0xD001
        private const val DEFAULT_CHUNK = 1024

        // A DataX message holds at most 16383 bytes, header included.
        private const val MAX_CHUNK = 16_000
        private const val DEFAULT_QUALITY = 85
        private const val PARALLEL = 4
        private const val TIMEOUT_MS = 20_000L
        private val HEADERS = MapSerializer(String.serializer(), LooseString.nullable)
        private val MESSAGE_AUTHORITIES = setOf("sms", "mms")
    }
}
