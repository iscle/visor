package com.macedonga.visor.data.live

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import com.macedonga.visor.data.media.DefaultAlbumRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.media.AacFormat
import com.macedonga.visor.domain.model.media.LiveSettings
import com.macedonga.visor.domain.model.media.RecordStart
import com.macedonga.visor.domain.model.media.RecordingState
import com.macedonga.visor.domain.model.media.VideoFrame
import com.macedonga.visor.domain.repository.media.LiveOutputRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * Where the stream goes besides the screen: the replay ring always, an MP4 while recording, an RTMP server while
 * broadcasting. Fed by [DefaultLiveRepository] with every frame and audio packet as it arrives.
 */
@Singleton
class DefaultLiveOutputRepository @Inject constructor(@ApplicationContext private val context: Context, private val albums: DefaultAlbumRepository, scopes: CoroutineScopes, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher) : LiveOutputRepository {
    private val scope = scopes.io("LiveOutputs")
    private val replayLock = Mutex()
    private val recordLock = Mutex()

    override val replay = ReplayRing(LiveSettings().replaySeconds * 1_000_000L)
    override val broadcast = Broadcast(scope, ioDispatcher = ioDispatcher)

    private val _recording = MutableStateFlow<RecordingState?>(null)
    override val recording: StateFlow<RecordingState?> = _recording.asStateFlow()

    /** The last thing saved, for the screen to show; a video or a photo. */
    private val _saved = MutableStateFlow<Uri?>(null)
    val saved: StateFlow<Uri?> = _saved.asStateFlow()

    @Volatile private var mp4: Mp4Recording? = null
    @Volatile override var config: ByteArray? = null
        private set
    @Volatile override var aac: AacFormat? = null
        private set

    fun onConfig(next: ByteArray) {
        config = next
        replay.config(next)
    }

    fun onAudioFormat(format: AacFormat) {
        if (aac?.asc?.contentEquals(format.asc) == true) return
        aac = format
        synchronized(this) {
            player?.release()
            player = runCatching { AacPlayer(format) }.getOrNull()?.also { it.listening = listening }
        }
    }

    private var player: AacPlayer? = null

    /** The glasses' microphones in the phone's speaker. */
    @Volatile
    override var listening = false
        set(value) {
            field = value
            synchronized(this) { player?.listening = value }
        }

    fun onVideo(input: VideoFrame) {
        val frame = VideoFrame(input.seq, rebase(input.ptsUs), input.data, input.arrivedNs, input.codec)
        replay.add(frame)
        mp4?.let { r -> runCatching { synchronized(r) { r.video(frame) } } }
        broadcast.video(frame)
    }

    fun onAudio(input: AudioPacket) {
        val packet = AudioPacket(input.ptsUs + shift, input.data)
        replay.add(packet)
        mp4?.let { r -> runCatching { synchronized(r) { r.audio(packet) } } }
        broadcast.audio(packet)
        if (listening) synchronized(this) { player?.feed(input) }
    }

    // A restarted stream starts its clock again; everything downstream wants one clock that only goes forward.
    @Volatile private var shift = 0L
    private var lastIn = -1L
    private var lastOut = -1L

    private fun rebase(pts: Long): Long {
        if (lastIn >= 0 && (pts <= lastIn || pts - lastIn > JUMP_US)) shift = lastOut + FRAME_US - pts
        lastIn = pts
        lastOut = pts + shift
        return lastOut
    }

    override suspend fun startRecording(): RecordStart = recordLock.withLock {
        withContext(ioDispatcher) {
            val c = config ?: return@withContext RecordStart.NOT_READY
            if (mp4 != null) return@withContext RecordStart.STARTED
            val now = System.currentTimeMillis()
            mp4 = runCatching { Mp4Recording(context, c, aac, "Visor_${stamp(now)}.mp4", now, albums.videosPath()) }.getOrNull()
                ?: return@withContext RecordStart.FAILED
            _recording.value = RecordingState(now)
            RecordStart.STARTED
        }
    }

    override suspend fun stopRecording(): String? = recordLock.withLock {
        withContext(ioDispatcher) {
            val r = mp4 ?: return@withContext null
            mp4 = null
            _recording.value = null
            synchronized(r) { r.finish() }?.also { albums.follow(it, r.album, video = true) }.also { _saved.value = it }?.toString()
        }
    }

    override suspend fun saveReplay(): String? = replayLock.withLock {
        withContext(ioDispatcher) {
            val held = replay.take() ?: return@withContext null
            val duration = (held.video.last().ptsUs - held.video.first().ptsUs) / 1000
            val takenAt = System.currentTimeMillis() - duration
            val r = Mp4Recording(context, held.config, aac.takeIf { held.audio.isNotEmpty() }, "Visor_${stamp(takenAt)}_replay.mp4", takenAt, albums.videosPath())
            // Interleaved by time, as the muxer prefers. A failed write keeps what came before it.
            runCatching {
                var a = 0
                for (frame in held.video) {
                    while (a < held.audio.size && held.audio[a].ptsUs <= frame.ptsUs) r.audio(held.audio[a++])
                    r.video(frame)
                }
            }
            r.finish()?.also { albums.follow(it, r.album, video = true) }.also { _saved.value = it }?.toString()
        }
    }

    override suspend fun saveFrame(): String? = withContext(ioDispatcher) {
        val jpeg = replay.lastPicture()?.let { it.grabJpeg(quality = 95) } ?: return@withContext null
        savePhoto(jpeg, System.currentTimeMillis())
    }

    override suspend fun savePhoto(bytes: ByteArray, takenAt: Long, heic: Boolean): String? = withContext(ioDispatcher) {
        val path = albums.photosPath()
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, "Visor_${stamp(takenAt)}" + if (heic) ".heic" else ".jpg")
            put(MediaStore.MediaColumns.MIME_TYPE, if (heic) "image/heic" else "image/jpeg")
            put(MediaStore.MediaColumns.RELATIVE_PATH, path)
            put(MediaStore.MediaColumns.DATE_TAKEN, takenAt)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val resolver = context.contentResolver
        val uri = runCatching { resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return@withContext null
        val written = runCatching { resolver.openOutputStream(uri)?.use { it.write(bytes) } != null }.getOrDefault(false)
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return@withContext null
        }
        runCatching { resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null) }
        albums.follow(uri, path, video = false)
        _saved.value = uri
        uri.toString()
    }

    /** The person stopped the stream: a recording in progress is closed and kept, a broadcast ends. */
    fun onStreamEnded() {
        scope.launch { stopRecording() }
        broadcast.stop()
    }

    /** A new stream: the ring starts empty. */
    fun onStreamStarted() {
        replay.clear()
    }

    private fun stamp(at: Long) = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date(at))

    companion object {
        private const val JUMP_US = 3_000_000L
        private const val FRAME_US = 33_000L
    }
}
