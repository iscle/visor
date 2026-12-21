package com.macedonga.visor.data.band

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.protocol.BtPeer
import com.macedonga.visor.data.proto.meta.btpeerconnection.BlePairingInfo
import com.macedonga.visor.domain.model.band.PairedBand
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.repository.band.PairedBandsRepository
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull

/**
 * svc41109, bt_peer_connection: the Display's own pairing with the Neural Band. GET_BLE_PAIRING_INFO (1) is answered
 * with BLE_PAIRING_INFO (2), which names the Display's own addresses, what it supports and the bands it has paired.
 */
@Singleton
class DefaultPairedBandsRepository @Inject constructor(private val connection: DefaultGlassesRepository) :
    PairedBandsRepository {
    private val lock = Mutex()
    private val _bands = MutableStateFlow<List<PairedBand>?>(null)

    override val bands: StateFlow<List<PairedBand>?> = _bands.asStateFlow()

    override suspend fun ask() {
        refresh()
    }

    /** Asks the Display again; without an answer [bands] stays as it was and the answer is null. */
    suspend fun refresh(): BlePairingInfo? = lock.withLock {
        if (connection.state.value.link != LinkState.READY) return@withLock null
        val answer = withTimeoutOrNull(ANSWER_MS) {
            connection.serviceData
                .onSubscription {
                    connection.submit {
                        it.sendOnService(
                            BtPeer.SERVICE,
                            BtPeer.GET_BLE_PAIRING_INFO,
                            ByteArray(0)
                        )
                    }
                }
                .first { it.serviceId == BtPeer.SERVICE && it.messageType == BtPeer.BLE_PAIRING_INFO }
                .payload
        } ?: return@withLock null
        val (info, found) = runCatching {
            val parsed = BlePairingInfo.parseFrom(answer)
            parsed to parsed.pairedPeersList.map { PairedBand(it.isConnected) }
        }.getOrNull() ?: return@withLock null
        _bands.value = found
        info
    }

    private companion object {
        const val ANSWER_MS = 8_000L
    }
}
