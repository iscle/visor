package com.macedonga.visor.data.setup

import android.content.Context
import com.macedonga.visor.connection.GlassesService
import com.macedonga.visor.data.account.MetaLogin
import com.macedonga.visor.data.glasses.connection.GlassesConnection
import com.macedonga.visor.data.glasses.connection.TransportFactory
import com.macedonga.visor.data.glasses.transport.LeKeeper
import com.macedonga.visor.data.identity.IdentityStore
import com.macedonga.visor.data.identity.devicePublicKey
import com.macedonga.visor.data.identity.nowIso
import com.macedonga.visor.data.identity.provision.provision
import com.macedonga.visor.data.log.EventLog
import com.macedonga.visor.data.media.MediaImport
import com.macedonga.visor.domain.model.glasses.BundleState
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.IdentityBundle
import com.macedonga.visor.domain.model.setup.ProvisionStep
import com.macedonga.visor.domain.model.setup.WrongOwnerError
import com.macedonga.visor.domain.model.setup.words
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Runs one change owner setup, and keeps its progress for whoever is watching. */
@Singleton
class Provisioner @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: GlassesConnection,
    private val store: IdentityStore,
    private val transports: TransportFactory,
    private val login: MetaLogin,
    private val log: EventLog,
    private val keeper: LeKeeper,
    private val media: MediaImport,
) {
    sealed interface Status {
        data object Idle : Status
        data class Running(val reached: List<ProvisionStep>) : Status
        data class Done(val target: GlassesTarget) : Status
        data class Failed(val reached: List<ProvisionStep>, val wrongOwner: Boolean = false) : Status
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val _status = MutableStateFlow<Status>(Status.Idle)
    val status: StateFlow<Status> = _status.asStateFlow()

    fun start(address: String) {
        if (_status.value is Status.Running) return
        val reached = mutableListOf<ProvisionStep>()
        _status.value = Status.Running(emptyList())
        log.add("Setup: starting on $address")
        scope.launch {
            // A failure lets go of the LE hold only once this setup took it from the service.
            var held = false
            try {
                releaseTheLink()
                // Over LE when it comes up: folded in pairing mode the glasses may not answer on RFCOMM.
                keeper.hold(address)
                held = true
                val existing = withContext(Dispatchers.IO) { store.ownerKeyPem() }
                log.add(if (existing != null) "Setup: reusing the owner key already on this phone" else "Setup: making a new owner key")
                val result = provision(
                    transport = transports.create(GlassesLink.Bluetooth(address)),
                    source = login.source,
                    existingKeyPem = existing,
                    onStep = { step ->
                        reached += step
                        _status.value = Status.Running(reached.toList())
                        log.add("Setup: ${step.words()}")
                    },
                    onLink = { log.add("Setup: link $it") },
                )
                withContext(Dispatchers.IO) {
                    store.save(
                        IdentityBundle(
                            privateKeyPem = result.keyPem,
                            glassesAddress = address,
                            serial = result.serial,
                            createdAt = nowIso(),
                            provenance = "change-owner",
                            state = BundleState.UNVERIFIED,
                            devicePublicKey = result.deviceEcPublicKey ?: devicePublicKey(result.deviceCert),
                        ),
                    )
                }
                log.add("Setup: owner changed. Serial ${result.serial}, key reused: ${result.reusedKey}")
                _status.value = Status.Done(GlassesTarget(GlassesLink.Bluetooth(address), result.serial))
            } catch (error: Exception) {
                val reason = error.message ?: error.javaClass.simpleName
                log.add("Setup failed: $reason")
                if (held) keeper.release()
                _status.value = Status.Failed(reached.toList(), wrongOwner = error is WrongOwnerError)
            }
        }
    }

    /** Back to idle once the screen has shown the result. */
    fun reset() {
        if (_status.value !is Status.Running) _status.value = Status.Idle
    }

    /** Stop the service and wait for its socket to close. */
    private suspend fun releaseTheLink() {
        // An import holds Wi-Fi Direct and pauses Bluetooth: it goes first, and leaves both as they were.
        withTimeoutOrNull(RELEASE_TIMEOUT_MILLIS) { media.stop() }
        if (!connection.running.value) return
        log.add("Setup: stopping the current connection first")
        GlassesService.stop(context)
        withTimeoutOrNull(RELEASE_TIMEOUT_MILLIS) { connection.running.first { !it } }
            ?: throw IllegalStateException("the current connection did not let go of the glasses")
    }

    private companion object {
        const val RELEASE_TIMEOUT_MILLIS = 10_000L
    }
}
