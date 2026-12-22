package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.proto.meta.cloudconfiguration.proto.QueryNetworksResult
import com.macedonga.visor.data.proto.meta.cloudconfiguration.proto.RemoveNetworkResult
import com.macedonga.visor.data.proto.meta.cloudconfiguration.proto.removeNetwork
import com.macedonga.visor.data.proto.meta.cloudconfiguration.proto.saveNetwork
import com.macedonga.visor.data.proto.meta.cloudconfiguration.proto.saveNetworkList
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceAppID
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceStartAppResponse
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.WifiAnswer
import com.macedonga.visor.domain.repository.glasses.WifiNetworkRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/** svc47, cloud configuration: the Wi-Fi networks the glasses keep. Its answers come on [DefaultGlassesRepository.serviceData]. */
const val SVC_CLOUD_CONFIG = 47
private const val MT_REMOVE_NETWORK = 3
private const val MT_REMOVE_NETWORK_RESULT = 4
private const val MT_QUERY_NETWORKS = 5
private const val MT_QUERY_NETWORKS_RESULT = 6
private const val MT_SAVE_NETWORK = 1
private const val MT_SAVE_NETWORK_LIST = 18
private const val MT_SAVE_NETWORK_RESULT = 2

private const val APP_CLOUD_CONFIGURATION = CompanionDeviceAppID.CLOUD_CONFIGURATION_VALUE

private const val SECURITY_OPEN = 1
private const val SECURITY_WPA_PSK = 3
private const val RANDOMIZATION_PUBLIC = 1
private const val REQUEST_CONNECT = 2

private const val ANSWER_MS = 15_000L

/** Lists, saves and removes the Wi-Fi networks the glasses keep. One request at a time. */
@Singleton
class DefaultWifiNetworkRepository @Inject constructor(private val connection: DefaultGlassesRepository, scopes: CoroutineScopes, private val snApp: SnApp) : WifiNetworkRepository {

    private val lock = Mutex()
    private val scope = scopes.default("GlassesWifi")

    // The glasses' cloud configuration app, started before the first request of a connection.
    @Volatile
    private var started = false

    init {
        scope.launch {
            connection.state.map { it.link == LinkState.READY }.distinctUntilChanged().collect { up -> if (!up) started = false }
        }
    }

    private val _notes = MutableSharedFlow<String>(extraBufferCapacity = 64)

    /** What was asked and answered, for the event log. */
    val notes: SharedFlow<String> = _notes.asSharedFlow()

    override suspend fun saved(): List<String>? = lock.withLock {
        val answer = ask(MT_QUERY_NETWORKS, ByteArray(0), MT_QUERY_NETWORKS_RESULT)
        if (answer == null) null else readList(answer)
    }

    /** The passphrase the glasses keep for [ssid], or null. A secret: never logged. */
    suspend fun keyOf(ssid: String): String? = lock.withLock {
        val answer = ask(MT_QUERY_NETWORKS, ByteArray(0), MT_QUERY_NETWORKS_RESULT) ?: return null
        val list = QueryNetworksResult.parseFrom(answer)
        if (list.statusValue != 0) return null
        list.resultsList.firstOrNull { it.ssid == ssid }?.takeIf { it.hasSecurityKey() }?.securityKey
    }

    private fun readList(answer: ByteArray): List<String>? {
        val list = QueryNetworksResult.parseFrom(answer)
        if (list.statusValue != 0) {
            note("list refused, status ${list.statusValue}")
            return null
        }
        return list.resultsList.map { it.ssid }.filter { it.isNotBlank() }
    }

    override suspend fun save(ssid: String, passphrase: String, open: Boolean): WifiAnswer = lock.withLock {
        val network = saveNetwork {
            this.ssid = ssid
            if (!open) this.securityKey = passphrase
            securityTypeValue = if (open) SECURITY_OPEN else SECURITY_WPA_PSK
            validateNetwork = true
            randomizationTypeValue = RANDOMIZATION_PUBLIC
            requestTypeValue = REQUEST_CONNECT
            // As the Meta app saves every network: one saved under the name already is replaced.
            replace = true
        }
        // The Display's firmware knows only the single SaveNetwork (type 1) and answers the list (18) with 0xD001.
        val answer = ask(MT_SAVE_NETWORK, network.toByteArray(), MT_SAVE_NETWORK_RESULT)
            ?: ask(MT_SAVE_NETWORK_LIST, saveNetworkList { networks += network }.toByteArray(), MT_SAVE_NETWORK_RESULT)
        WifiAnswer.of(answer?.let { RemoveNetworkResult.parseFrom(it).statusValue.also { status -> note("save: status $status") } })
    }

    override suspend fun remove(ssid: String): WifiAnswer = lock.withLock {
        val answer = ask(MT_REMOVE_NETWORK, removeNetwork { this.ssid = ssid }.toByteArray(), MT_REMOVE_NETWORK_RESULT)
        WifiAnswer.of(answer?.let { RemoveNetworkResult.parseFrom(it).statusValue.also { status -> note("remove: status $status") } })
    }

    /** Sends one svc47 message and returns the answer's payload, or null after [ANSWER_MS]. */
    private suspend fun ask(type: Int, payload: ByteArray, answer: Int): ByteArray? {
        if (connection.state.value.link != LinkState.READY) return null
        if (!started && !startApp()) return null
        val reply = withTimeoutOrNull(ANSWER_MS) {
            connection.serviceData
                .onSubscription { connection.submit { it.sendOnService(SVC_CLOUD_CONFIG, type, payload) } }
                .first { it.serviceId == SVC_CLOUD_CONFIG && it.messageType == answer }
                .payload
        }
        if (reply == null) {
            // The app may have stopped with the link; the next request starts it again.
            started = false
            note("no answer to type $type")
        }
        return reply
    }

    /** Starts the cloud configuration app on svc28, as the Meta app does first. True when it runs. */
    private suspend fun startApp(): Boolean {
        val code = withTimeoutOrNull(ANSWER_MS) {
            connection.serviceData
                .onSubscription {
                    connection.submit { it.sendOnService(SVC_STATUS, SnApp.MT_START_APP, snApp.app(APP_CLOUD_CONFIGURATION)) }
                }
                .first { it.serviceId == SVC_STATUS && it.messageType == SnApp.MT_START_APP_RESPONSE }
                .let { CompanionDeviceStartAppResponse.parseFrom(it.payload).errorCodeValue }
        }
        started = snApp.started(code)
        if (!started) note("cloud configuration did not start, code ${code ?: "none"}")
        return started
    }

    private fun note(text: String) {
        _notes.tryEmit(text)
    }
}
