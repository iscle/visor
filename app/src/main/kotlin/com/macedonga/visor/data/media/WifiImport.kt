package com.macedonga.visor.data.media

import android.content.Context
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.LINK_WIFI
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.PhoneGroup
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.WifiUnavailable
import com.macedonga.visor.data.glasses.connection.joinGlasses
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.media.MediaNotes.Companion.now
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
) {
    // The main files asked for over Wi-Fi and not saved yet: once none are left, Wi-Fi is let go at once.
    @Volatile
    private var awaited: Set<String> = emptySet()

    /** True from the join request until Bluetooth is back, so its drop does not abandon Wi-Fi files. */
    @Volatile
    var onWifi = false
        private set

    /** Airship has handed over [assetId], saved or not. */
    fun arrived(assetId: String) {
        awaited = awaited - assetId
    }

    /** True when everything asked for came. Throws [WifiUnavailable] when Wi-Fi Direct could not be had. */
    suspend fun fetch(captures: List<Capture>): Boolean {
        val target = connection.state.value.target ?: throw WifiUnavailable("no glasses connected")
        val bundle = store.load(target.serial)
            ?: throw WifiUnavailable("these glasses have no key on this phone")
        val group = PhoneGroup(context, lastFrequency, notes::say)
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
            notes.say("The glasses joined at ${result.address}")
            return receive(
                GlassesTarget(
                    GlassesLink.Wifi(
                        checkNotNull(result.address),
                        result.port
                    ), target.serial
                ), bundle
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
                }
            }
        }
    }

    /** One session over Wi-Fi, held until airship has been quiet for a while. True when everything asked for came. */
    private suspend fun receive(target: GlassesTarget, bundle: IdentityBundle): Boolean =
        coroutineScope {
            val host = hosts.create(target, bundle)
            val ready = CompletableDeferred<Boolean>()
            var lost = false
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
                val expecting = awaited.isNotEmpty()
                while (!lost) {
                    delay(250)
                    val idle = receiver.transfers.value.isEmpty()
                    // Done once every named file is saved or the glasses report an empty queue.
                    if (idle && expecting && awaited.isEmpty()) break
                    if (idle && !expecting && receiver.queueEmptyAt > readyAt) break
                    val quiet = now() - maxOf(receiver.lastActivity, readyAt)
                    if (quiet > IDLE_MILLIS || now() - readyAt > MAX_MILLIS) break
                }
                notes.say(if (lost) "The Wi-Fi link dropped" else "Done over Wi-Fi")
                !expecting || awaited.isEmpty()
            } finally {
                host.stop()
                watcher.cancel()
            }
        }

    private companion object {
        const val JOIN_TIMEOUT_MILLIS = 45_000L
        const val SESSION_TIMEOUT_MILLIS = 45_000L
        const val IDLE_MILLIS = 12_000L
        const val MAX_MILLIS = 30 * 60_000L
    }
}
