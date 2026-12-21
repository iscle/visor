package com.macedonga.visor.debug

import android.content.Context
import com.macedonga.visor.data.glasses.protocol.Dat
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.GlassesSession
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.session.SessionCommand
import com.macedonga.visor.data.glasses.transport.BluetoothLeTransport
import com.macedonga.visor.data.identity.BundleCredentials
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.identity.isoSeconds
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.dat.DwaApiResponse
import com.macedonga.visor.data.proto.dat.DwaEvent
import com.macedonga.visor.data.proto.dat.MotionEventPayload
import com.macedonga.visor.data.proto.meta.coreux.session.proto.SessionStartResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.glasses.BundleState
import com.macedonga.visor.domain.model.glasses.LinkState
import java.security.PrivateKey
import java.time.Instant
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

/**
 * Debug only: a link of Visor's own to the Display under its app key, trusted on svc79 against the constellation
 * manifest as Meta's toolkit's links are, and a toolkit session on it (svc7009, then the toolkit app on svc6500).
 * Every step goes to the event log as "AppLink:".
 */
@Singleton
class AppLinkProbe @Inject constructor(scopes: CoroutineScopes, @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher, private val dat: Dat) {
    private val scope = scopes.default("AppLinkProbe")
    private var session: GlassesSession? = null
    private var job: Job? = null

    // A MotionSample's source.
    private val ids = AtomicInteger()
    private val samples = AtomicInteger()
    private val bandSamples = AtomicInteger()

    fun start(
        context: Context,
        address: String,
        pem: ByteArray,
        version: Long,
        salt: ByteArray,
        tag: Int,
        sign: Int,
        dam: Boolean,
        log: DefaultEventLogRepository
    ): String {
        val credentials = BundleCredentials(
            IdentityBundle(
                pem,
                address,
                "visor-app",
                Instant.now().isoSeconds(),
                "app",
                BundleState.VERIFIED.value
            )
        )
        return start(
            context,
            address,
            credentials.appEcKey,
            credentials.appPublicKey,
            version,
            salt,
            tag,
            sign,
            dam,
            log
        )
    }

    fun start(
        context: Context,
        address: String,
        key: PrivateKey,
        publicKey: ByteArray,
        version: Long,
        salt: ByteArray,
        tag: Int,
        sign: Int,
        dam: Boolean,
        log: DefaultEventLogRepository
    ): String {
        stop()
        val trust = ProbeConstellationTrust(
            key,
            publicKey,
            version,
            salt,
            tag,
            sign
        ) { log.add("AppLink: $it") }
        val opened = GlassesSession(BluetoothLeTransport(context, address, ioDispatcher = ioDispatcher), trust)
        session = opened
        job = scope.launch {
            opened.events.collect { event ->
                when (event) {
                    is LinkStateChanged -> {
                        log.add("AppLink: link ${event.state} ${event.reason}".trim())
                        if (event.state == LinkState.READY) {
                            log.add("AppLink: trust ${opened.trustResult}")
                            send(
                                Dat.SESSION_SERVICE,
                                Dat.SESSION_START_REQUEST,
                                dat.sessionStart(
                                    "com.macedonga.visor",
                                    UUID.randomUUID().toString(),
                                    "Visor",
                                    "1.0.1",
                                    dam
                                )
                            )
                        }
                    }

                    is ProtocolError -> log.add("AppLink: ${event.detail}")
                    is DataXError -> {
                        log.add(
                            "AppLink: svc${event.serviceId} status 0x%04x".format(
                                Locale.ROOT,
                                event.errorId
                            )
                        )
                        // A refused channel is dead: the next request opens a fresh one.
                        if (event.serviceId == Dat.DWA_SERVICE) dwaChannel = null
                    }

                    is ServiceData -> heard(event, log)
                    else -> Unit
                }
            }
        }
        opened.start(scope)
        return "connecting to $address with manifest $version"
    }

    /** Adds a capability on the toolkit app, then sends its first request: motion at [rateHz], or a test layout. */
    fun capability(capability: Int, payload: ByteArray?): String {
        val now = System.currentTimeMillis()
        send(
            Dat.DWA_SERVICE,
            Dat.REQUEST,
            dat.request(
                "add-${ids.incrementAndGet()}",
                capability,
                dat.addCapability(capability),
                now
            )
        )
        if (payload != null) {
            dat.requests("req-${ids.incrementAndGet()}", capability, payload, now)
                .forEach { send(Dat.DWA_SERVICE, Dat.REQUEST, it) }
        }
        return "sent to capability $capability"
    }

    fun stop(): String {
        val running = session ?: return "no app link"
        runBlocking { running.stop() }
        job?.cancel()
        session = null
        return "stopped; ${samples.getAndSet(0)} motion samples"
    }

    @Volatile
    private var dwaChannel: Int? = null

    private fun send(service: Int, type: Int, payload: ByteArray) {
        session?.submit(
            SessionCommand { s ->
                val connection = s.connection ?: return@SessionCommand
                if (service != Dat.DWA_SERVICE) return@SessionCommand connection.sendOnService(
                    service,
                    type,
                    payload
                )
                // The toolkit app's own channel, opened once it is up, so a refusal before then does not stick. Only the
                // opening frame names the service: one that names it again reads as a new open.
                val open = dwaChannel
                if (open != null) return@SessionCommand connection.send(
                    open,
                    payload,
                    messageType = type
                )
                val channel = connection.openChannel(service).also { dwaChannel = it }
                connection.send(channel, payload, messageType = type, serviceId = service)
            },
        )
    }

    private fun heard(event: ServiceData, log: DefaultEventLogRepository) {
        when (event.serviceId) {
            Dat.SESSION_SERVICE -> if (event.messageType == Dat.SESSION_START_RESPONSE) {
                val started = SessionStartResponse.parseFrom(event.payload)
                log.add("AppLink: session status ${started.statusValue}, toolkit app ${started.dwaVersionName}, launch ${started.dwaLaunchStatusValue}, compatibility ${started.dwaCompatibilityStatusValue}")
                // The toolkit app needs about a second to come up after the launch before it hears svc6500.
                if (started.statusValue == Dat.START_OK && started.dwaLaunchStatusValue == 1) scope.launch {
                    delay(2_000)
                    log.add("AppLink: ${capability(Dat.IMU, dat.motionStart(10))}")
                }
            } else {
                log.add("AppLink: svc7009 type ${event.messageType} ${event.payload.toHexString()}")
            }

            Dat.DWA_SERVICE -> when (event.messageType) {
                Dat.RESPONSE -> DwaApiResponse.parseFrom(event.payload).let {
                    val error =
                        if (it.hasError()) "${it.error.code}: ${it.error.message}" else "none"
                    log.add("AppLink: response ${it.requestMessageId} capability ${it.capability} status ${it.status} active ${it.addCapability.active} error $error denied ${it.capabilityDenied.reason}")
                }

                Dat.EVENT -> DwaEvent.parseFrom(event.payload).let { e ->
                    val motion =
                        if (e.capability == Dat.IMU) MotionEventPayload.parseFrom(e.capabilityEventPayload).imuData.samplesList else emptyList()
                    val n = samples.addAndGet(motion.size)
                    bandSamples.addAndGet(motion.count { it.source == SOURCE_BAND })
                    when {
                        motion.isNotEmpty() -> if (n % 50 < motion.size) {
                            val a = motion.last().accelerometer
                            log.add(
                                "AppLink: $n motion samples (${bandSamples.get()} from the band), last accelerometer ${a.x} ${a.y} ${a.z}, orientation ${
                                    motion.last().hasOrientation()
                                }"
                            )
                        }

                        e.hasHeartbeat() -> Unit
                        else -> log.add(
                            "AppLink: event capability ${e.capability} shutdown ${e.forcedShutdown.reason} ${
                                e.capabilityEventPayload.toByteArray().toHexString()
                            }"
                        )
                    }
                }

                else -> log.add("AppLink: svc6500 type ${event.messageType} ${event.payload.toHexString()}")
            }

            else -> log.add("AppLink: svc${event.serviceId} type ${event.messageType} ${event.payload.size} bytes")
        }
    }
}

private const val SOURCE_BAND = 2
