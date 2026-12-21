package com.macedonga.visor.data.setup

import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.TransportFactory
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.devicePublicKey
import com.macedonga.visor.data.identity.isoSeconds
import com.macedonga.visor.data.identity.provision.ChangeOwner
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.media.DefaultMediaImportRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.BundleState
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.setup.ProvisionFailure
import com.macedonga.visor.domain.model.setup.ProvisionStatus
import com.macedonga.visor.domain.model.setup.ProvisionStep
import com.macedonga.visor.domain.model.setup.ProvisioningError
import com.macedonga.visor.domain.repository.glasses.ConnectionControl
import com.macedonga.visor.domain.repository.setup.ProvisioningRepository
import java.time.Instant
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Runs one change owner setup, and keeps its progress for whoever is watching. */
@Singleton
class DefaultProvisioningRepository @Inject constructor(
    private val control: ConnectionControl,
    private val connection: DefaultGlassesRepository,
    private val store: DefaultOwnedPairsRepository,
    private val transports: TransportFactory,
    private val login: DefaultLoginRepository,
    private val log: DefaultEventLogRepository,
    private val keeper: DefaultLePresenceRepository,
    private val media: DefaultMediaImportRepository,
    private val changeOwner: ChangeOwner,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : ProvisioningRepository {

    private val scope = scopes.default("Provisioner")

    private val _status = MutableStateFlow<ProvisionStatus>(ProvisionStatus.Idle)
    override val status: StateFlow<ProvisionStatus> = _status.asStateFlow()

    override fun start(address: String) {
        if (_status.value is ProvisionStatus.Running) return
        val reached = mutableListOf<ProvisionStep>()
        _status.value = ProvisionStatus.Running(emptyList())
        log.add("Setup: starting on $address")
        scope.launch {
            // A failure lets go of the LE hold only once this setup took it from the service.
            var held = false
            try {
                releaseTheLink()
                // Over LE when it comes up: folded in pairing mode the glasses may not answer on RFCOMM.
                keeper.hold(address)
                held = true
                val existing = withContext(ioDispatcher) { store.ownerKeyPem() }
                log.add(if (existing != null) "Setup: reusing the owner key already on this phone" else "Setup: making a new owner key")
                val result = changeOwner.run(
                    transport = transports.create(GlassesLink.Bluetooth(address)),
                    source = login.source,
                    existingKeyPem = existing,
                    onStep = { step ->
                        reached += step
                        _status.value = ProvisionStatus.Running(reached.toList())
                        log.add("Setup: ${step.words()}")
                    },
                    onLink = { log.add("Setup: link $it") },
                )
                withContext(ioDispatcher) {
                    store.save(
                        IdentityBundle(
                            privateKeyPem = result.keyPem,
                            glassesAddress = address,
                            serial = result.serial,
                            createdAt = Instant.now().isoSeconds(),
                            provenance = "change-owner",
                            state = BundleState.UNVERIFIED.value,
                            devicePublicKey = result.deviceEcPublicKey
                                ?: result.deviceCert.devicePublicKey(),
                            deviceCertificate = result.deviceCert.takeIf { it.isNotEmpty() },
                            deviceEcKdk = result.deviceEcKdk,
                        ),
                    )
                }
                log.add("Setup: owner changed. Serial ${result.serial}, key reused: ${result.reusedKey}")
                _status.value = ProvisionStatus.Done(
                    GlassesTarget(
                        GlassesLink.Bluetooth(address),
                        result.serial
                    )
                )
            } catch (error: Exception) {
                val reason = error.message ?: error.javaClass.simpleName
                log.add("Setup failed: $reason")
                if (held) keeper.release()
                val cause = (error as? ProvisioningError)?.failure ?: ProvisionFailure.Stopped
                _status.value = ProvisionStatus.Failed(reached.toList(), cause)
            }
        }
    }

    override fun reset() {
        if (_status.value !is ProvisionStatus.Running) _status.value = ProvisionStatus.Idle
    }

    /** Stop the service and wait for its socket to close. */
    private suspend fun releaseTheLink() {
        // An import holds Wi-Fi Direct and pauses Bluetooth: it goes first, and leaves both as they were.
        withTimeoutOrNull(RELEASE_TIMEOUT_MILLIS) { media.stop() }
        if (connection.running.value) {
            log.add("Setup: stopping the current connection first")
            control.stop()
            withTimeoutOrNull(RELEASE_TIMEOUT_MILLIS) { connection.running.first { !it } }
                ?: throw IllegalStateException("the current connection did not let go of the glasses")
        }
        // Its LE link goes last, and would take the one setup is about to open with it.
        withTimeoutOrNull(RELEASE_TIMEOUT_MILLIS) { control.awaitReleased() }
    }

    private companion object {
        const val RELEASE_TIMEOUT_MILLIS = 10_000L
    }
}
