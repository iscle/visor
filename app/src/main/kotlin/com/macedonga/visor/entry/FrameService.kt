package com.macedonga.visor.entry

import android.app.Service
import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.os.SystemClock
import com.macedonga.visor.data.developer.DefaultDeveloperRepository
import com.macedonga.visor.data.live.DefaultLiveRepository
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * The Live view's picture, as JPEG stills, for apps that hold developer mode's token. One grab a tick serves every
 * subscriber; each gets a frame once its own interval has passed. Frames come only while a Live runs.
 */
@AndroidEntryPoint
class FrameService : Service() {
    @Inject lateinit var developer: DefaultDeveloperRepository
    @Inject lateinit var live: DefaultLiveRepository
    @Inject lateinit var log: DefaultEventLogRepository

    private class Subscriber(val who: String, val token: String, val gapMs: Long, var sentAt: Long = 0)

    @Inject
    lateinit var scopes: CoroutineScopes

    // Made once Hilt has injected, in onCreate; cancelled when the service ends.
    private val scope by lazy { scopes.default("FrameService") }
    private val subscribers = MutableStateFlow<Map<IBinder, Pair<Messenger, Subscriber>>>(emptyMap())
    private var tooBig = false

    private val inbox = Messenger(Handler(Looper.getMainLooper()) { msg -> take(msg); true })

    override fun onBind(intent: Intent): IBinder = inbox.binder

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            while (true) {
                combine(live.running, subscribers) { running, subs -> running && subs.isNotEmpty() }.first { it }
                val began = SystemClock.elapsedRealtime()
                val jpeg = runSuspendCatching { live.frameNow() }.getOrNull()
                if (jpeg != null && jpeg.size > MAX_BYTES) {
                    // Past what one Binder call carries.
                    if (!tooBig) log.add("Developer mode: a Live frame of ${jpeg.size / 1000} KB is too big to hand over")
                    tooBig = true
                } else if (jpeg != null) {
                    serve(jpeg)
                }
                val gap = subscribers.value.values.minOfOrNull { it.second.gapMs } ?: continue
                delay((gap - (SystemClock.elapsedRealtime() - began)).coerceAtLeast(MIN_PAUSE_MS))
            }
        }
    }

    override fun onDestroy() {
        scope.cancel()
        subscribers.value = emptyMap()
        super.onDestroy()
    }

    private fun take(msg: Message) {
        val client = msg.replyTo ?: return
        val who = packageManager.getNameForUid(msg.sendingUid) ?: "uid ${msg.sendingUid}"
        val data = runCatching { msg.data }.getOrNull()
        when (msg.what) {
            DefaultDeveloperRepository.FRAMES_SUBSCRIBE -> {
                val token = runCatching { data?.getString(DefaultDeveloperRepository.EXTRA_TOKEN) }.getOrNull()
                val refused = when {
                    !developer.on.value -> OFF
                    !developer.holds(token) -> TOKEN
                    else -> null
                }
                if (refused != null) {
                    log.add("Developer mode: no Live frames for $who: $refused")
                    send(client, DefaultDeveloperRepository.FRAMES_REFUSED, Bundle().apply { putString(DefaultDeveloperRepository.EXTRA_REASON, refused) })
                    return
                }
                val gap = (runCatching { data?.getLong(DefaultDeveloperRepository.EXTRA_INTERVAL_MS) }.getOrNull()?.takeIf { it > 0 } ?: DEFAULT_GAP_MS).coerceAtLeast(MIN_GAP_MS)
                val sub = Subscriber(who, token!!, gap)
                subscribers.update { it + (client.binder to (client to sub)) }
                log.add("Developer mode: Live frames for $who every $gap ms")
            }
            DefaultDeveloperRepository.FRAMES_UNSUBSCRIBE ->
                subscribers.getAndUpdate { it - client.binder }[client.binder]?.let { log.add("Developer mode: no more Live frames for ${it.second.who}") }
        }
    }

    private fun serve(jpeg: ByteArray) {
        val now = SystemClock.elapsedRealtime()
        for ((key, entry) in subscribers.value) {
            val (client, sub) = entry
            // The mode turned off or the token renewed since it subscribed.
            if (!developer.on.value || !developer.holds(sub.token)) {
                subscribers.update { it - key }
                log.add("Developer mode: no more Live frames for ${sub.who}")
                send(client, DefaultDeveloperRepository.FRAMES_REFUSED, Bundle().apply { putString(DefaultDeveloperRepository.EXTRA_REASON, if (developer.on.value) TOKEN else OFF) })
                continue
            }
            // A grab takes a while: a frame a little early beats one a whole tick late.
            if (now - sub.sentAt < sub.gapMs - SLACK_MS) continue
            val frame = Bundle().apply {
                putByteArray(DefaultDeveloperRepository.EXTRA_JPEG, jpeg)
                putLong(DefaultDeveloperRepository.EXTRA_TIME, System.currentTimeMillis())
            }
            if (send(client, DefaultDeveloperRepository.FRAMES_FRAME, frame)) sub.sentAt = now else subscribers.update { it - key }
        }
    }

    private fun send(client: Messenger, what: Int, data: Bundle): Boolean = try {
        client.send(Message.obtain(null, what).apply { this.data = data })
        true
    } catch (_: RemoteException) {
        false
    }

    private companion object {
        const val OFF = "OFF"
        const val TOKEN = "TOKEN"
        const val DEFAULT_GAP_MS = 1_000L
        const val MIN_GAP_MS = 200L
        const val MIN_PAUSE_MS = 20L
        const val SLACK_MS = 50L
        const val MAX_BYTES = 900_000
    }
}
