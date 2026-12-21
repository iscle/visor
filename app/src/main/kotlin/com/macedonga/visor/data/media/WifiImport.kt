package com.macedonga.visor.data.media

import android.content.Context
import com.macedonga.visor.data.glasses.connection.AwareResult
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.LINK_WIFI
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.MT_END_WIFI_SESSION
import com.macedonga.visor.data.glasses.connection.PhoneGroup
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SessionHost
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.WifiUnavailable
import com.macedonga.visor.data.glasses.connection.destroyAware
import com.macedonga.visor.data.glasses.connection.destroyAwareOnceBack
import com.macedonga.visor.data.glasses.connection.joinGlasses
import com.macedonga.visor.data.glasses.connection.leaveWifi
import com.macedonga.visor.data.glasses.connection.leaveWifiOnceBack
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.link.AwareLink
import com.macedonga.visor.data.media.MediaNotes.Companion.now
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.Capture
import com.macedonga.visor.domain.model.media.ImportFailure
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Brings captures over Wi-Fi Direct: a group of the phone's own, the glasses asked to join it over Bluetooth, then one
 * session over Wi-Fi held until airship is quiet. Bluetooth is paused meanwhile and resumed after, whatever happened.
 */
@Singleton
class WifiImport @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val receiver: AirshipReceiver,
    private val store: DefaultOwnedPairsRepository,
    private val hosts: SessionHostFactory,
    private val lastFrequency: LastFrequency,
    private val notes: MediaNotes,
    scopes: CoroutineScopes,
    private val aware: AwareLink,
) {
    private val scope = scopes.io("WifiImport")

    // The main files asked for over Wi-Fi and not saved yet: once none are left, Wi-Fi is let go at once.
    @Volatile
    private var awaited: Set<String> = emptySet()

    /** True from the join request until Bluetooth is back, so its drop does not abandon Wi-Fi files. */
    @Volatile
    var onWifi = false
        private set

    private val redelivery = Redelivery()

    // The glasses were told to leave the group over Wi-Fi, or ended the session themselves.
    @Volatile
    private var leftWifi = false

    /** Airship has handed over [assetId], saved or not. */
    fun arrived(assetId: String) {
        awaited = awaited - assetId
    }

    /** True when everything asked for came. Throws [WifiUnavailable] when Wi-Fi Direct could not be had. */
    suspend fun fetch(captures: List<Capture>): Boolean {
        val target = connection.state.value.target ?: throw WifiUnavailable("no glasses connected")
        val bundle = store.load(target.serial)
            ?: throw WifiUnavailable("these glasses have no key on this phone")
        if (aware.on) overAware(target, bundle, captures)?.let { return it }
        val group = PhoneGroup(context, lastFrequency, notes::say)
        var joined = false
        leftWifi = false
        try {
            notes.say("Starting Wi-Fi Direct")
            awaited = captures.flatMap { c -> c.wanted.map { it.id } }.toSet()
            group.create()
            onWifi = true
            notes.say("Asking the glasses to join ${group.ssid}")
            // Ask before the join: on Wi-Fi the glasses stop reading Bluetooth.
            val result = connection.joinGlasses(group.ssid,
                group.passphrase,
                timeoutMs = JOIN_TIMEOUT_MILLIS
            ) { link ->
                for (capture in captures) {
                    // The capture request skips a delivered asset, so that one is asked for by itself.
                    for (asset in capture.wanted) if (asset.delivered) link.requestAsset(capture.handle,
                        asset.id
                    )
                    link.requestCapture(capture.handle, LINK_WIFI)
                }
            } ?: throw WifiUnavailable(
                "the glasses did not answer the Wi-Fi join",
                ImportFailure.Kind.GLASSES_DID_NOT_JOIN
            )
            if (!result.ok) throw WifiUnavailable(
                "the glasses could not join Wi-Fi Direct (${result.statusName})",
                ImportFailure.Kind.GLASSES_DID_NOT_JOIN
            )
            joined = true
            notes.say("The glasses joined at ${result.address}")
            return receive(
                GlassesTarget(
                    GlassesLink.Wifi(
                        checkNotNull(result.address),
                        result.port
                    ), target.serial
                ), bundle, captures
            )
        } finally {
            awaited = emptySet()
            // Even when cancelled: a group left up or a session left paused would block the next import.
            withContext(NonCancellable) {
                group.remove()
                if (onWifi) {
                    onWifi = false
                    receiver.abandon()
                    connection.resume()
                    // Not heard over Wi-Fi: over Bluetooth, so they do not stay on a group that is gone.
                    if (joined && !leftWifi) scope.launch { connection.leaveWifiOnceBack(host = false) }
                }
            }
        }
    }

    /**
     * [fetch] over Wi-Fi Aware, the captures asked for over Bluetooth first. Null when no session came up over it, with
     * Bluetooth back and the glasses told to stop, for Wi-Fi Direct to be tried as ever.
     */
    internal suspend fun overAware(target: GlassesTarget, bundle: IdentityBundle, captures: List<Capture>): Boolean? {
        notes.say("Trying Wi-Fi Aware (experimental)")
        val up = when (val result = aware.open(notes::say)) {
            is AwareResult.Up -> result
            is AwareResult.Failed -> {
                notes.say("Wi-Fi Aware did not come up: ${result.failure.words}. Wi-Fi Direct instead")
                return null
            }
        }
        leftWifi = false
        var fellBack = false
        try {
            awaited = captures.flatMap { c -> c.wanted.map { it.id } }.toSet()
            onWifi = true
            // Out before Bluetooth pauses, as before a join.
            val asked = CompletableDeferred<Unit>()
            connection.submit { link ->
                for (capture in captures) {
                    for (asset in capture.wanted) if (asset.delivered) link.requestAsset(capture.handle, asset.id)
                    link.requestCapture(capture.handle, LINK_WIFI)
                }
                asked.complete(Unit)
            }
            withTimeoutOrNull(ASK_MILLIS) { asked.await() } ?: notes.say("Wi-Fi Aware: the capture requests did not go out over Bluetooth")
            val path = up.path
            return receive(GlassesTarget(GlassesLink.Wifi(path.host, path.port, path.sockets), target.serial), bundle, captures) { it.destroyAware() }
        } catch (unavailable: WifiUnavailable) {
            notes.say("Wi-Fi Aware: ${unavailable.message}. Wi-Fi Direct instead")
            fellBack = true
            return null
        } finally {
            awaited = emptySet()
            withContext(NonCancellable) {
                up.release()
                if (onWifi) {
                    onWifi = false
                    receiver.abandon()
                    connection.resume()
                    // Before Wi-Fi Direct, so the glasses' Wi-Fi is free for the join.
                    when {
                        leftWifi -> Unit
                        fellBack -> connection.destroyAwareOnceBack()
                        else -> scope.launch { connection.destroyAwareOnceBack() }
                    }
                }
            }
        }
    }

    /**
     * One session over Wi-Fi, held until airship has been quiet for a while or the glasses end it. True when everything
     * asked for came. The glasses are told to [leave] the group before it goes.
     */
    internal suspend fun receive(
        target: GlassesTarget,
        bundle: IdentityBundle,
        captures: List<Capture>,
        leave: suspend (DataXConnection) -> Unit = { it.leaveWifi(host = false) },
    ): Boolean =
        coroutineScope {
            val host = hosts.create(target, bundle)
            val ready = CompletableDeferred<Boolean>()
            var lost = false
            var ended = false
            // Connect first and let go of Bluetooth after: the window to connect is short.
            host.start(this)
            val watcher = launch {
                host.events.collect { event ->
                    when (event) {
                        is LinkStateChanged -> when (event.state) {
                            LinkState.READY -> ready.complete(true)
                            LinkState.LOST, LinkState.DISCONNECTED -> if (ready.isCompleted) lost =
                                true

                            else -> Unit
                        }

                        is ServiceData -> if (event.serviceId == SVC_ATC && event.messageType == MT_END_WIFI_SESSION) {
                            notes.say("The glasses ended the Wi-Fi session")
                            ended = true
                            lost = true
                        }
                        is ProtocolError -> notes.note("Wi-Fi: ${event.detail}")
                        else -> Unit
                    }
                }
            }
            try {
                connection.pause("Paused while media comes over Wi-Fi")
                receiver.abandon()
                if (withTimeoutOrNull(SESSION_TIMEOUT_MILLIS) { ready.await() } != true) {
                    throw WifiUnavailable(
                        "the glasses did not open a session over Wi-Fi",
                        ImportFailure.Kind.NO_WIFI_SESSION
                    )
                }
                notes.say("Connected over Wi-Fi")
                val readyAt = now()
                var askedAt = readyAt
                val expecting = awaited.isNotEmpty()
                while (!lost) {
                    delay(250)
                    val idle = receiver.transfers.value.isEmpty()
                    // Done once every named file is saved or the glasses report an empty queue.
                    if (idle && expecting && awaited.isEmpty()) break
                    if (idle && !expecting && receiver.queueEmptyAt > readyAt) break
                    val quiet = now() - maxOf(receiver.lastActivity, askedAt)
                    if (now() - readyAt > MAX_MILLIS) break
                    if (quiet <= IDLE_MILLIS) continue
                    // Quiet with files still owed: asked for again, a few times a capture, before giving up.
                    if (!idle || !expecting || !redeliver(host, captures)) break
                    askedAt = now()
                }
                if (!ended) notes.say(if (lost) "The Wi-Fi link dropped" else "Done over Wi-Fi")
                !expecting || awaited.isEmpty()
            } finally {
                // Cancelled, the session goes with this scope and nothing more gets out: the leave goes over Bluetooth.
                val cancelled = !isActive
                withContext(NonCancellable) {
                    if (ended) leftWifi = true
                    else if (ready.isCompleted && !lost && !cancelled) {
                        host.submit(leave)
                        leftWifi = true
                        delay(LEAVE_MILLIS)
                    }
                    host.stop()
                }
                watcher.cancel()
            }
        }

    /** Asks again on [host] for what of [captures] is still owed; false when there is nothing more to ask. */
    private fun redeliver(host: SessionHost, captures: List<Capture>): Boolean {
        val owed = awaited
        val asks = captures.mapNotNull { redelivery.next(it, owed) }
        if (asks.isEmpty()) return false
        notes.say("Asking again for ${asks.size} of them")
        host.submit { link -> for (ask in asks) ask(link) }
        return true
    }

    private companion object {
        const val JOIN_TIMEOUT_MILLIS = 45_000L
        const val ASK_MILLIS = 10_000L
        const val SESSION_TIMEOUT_MILLIS = 45_000L
        const val IDLE_MILLIS = 12_000L
        const val MAX_MILLIS = 30 * 60_000L
        // Time for the leave to go out before the session does.
        const val LEAVE_MILLIS = 300L
    }
}
