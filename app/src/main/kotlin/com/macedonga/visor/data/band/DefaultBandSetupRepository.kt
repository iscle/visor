package com.macedonga.visor.data.band

import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import com.macedonga.visor.data.account.DefaultLoginRepository
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.protocol.Band
import com.macedonga.visor.data.glasses.transport.BluetoothLeTransport
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.devicePublicKey
import com.macedonga.visor.data.identity.provision.ChangeOwner
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.setup.BAND_NAME
import com.macedonga.visor.data.setup.DefaultGlassesScanRepository
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.di.IoDispatcher
import com.macedonga.visor.domain.model.band.BandSetupFailure
import com.macedonga.visor.domain.model.band.BandSetupStatus
import com.macedonga.visor.domain.model.setup.BondFailed
import com.macedonga.visor.domain.model.setup.WrongOwnerError
import com.macedonga.visor.domain.repository.band.BandSetupRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Change owner on the Neural Band, as on the glasses: same svc36 steps, same owner key, over its own PSM. */
@Singleton
class DefaultBandSetupRepository @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val store: DefaultOwnedPairsRepository,
    private val bands: DefaultBandRecordRepository,
    private val link: DefaultBandRepository,
    private val nearby: DefaultGlassesScanRepository,
    private val login: DefaultLoginRepository,
    private val log: DefaultEventLogRepository,
    private val changeOwner: ChangeOwner,
    scopes: CoroutineScopes,
    @param:IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : BandSetupRepository {

    private val scope = scopes.default("BandSetup")
    private val _status = MutableStateFlow<BandSetupStatus>(BandSetupStatus.Idle)
    override val status: StateFlow<BandSetupStatus> = _status.asStateFlow()

    override fun start() {
        if (_status.value is BandSetupStatus.Running) return
        _status.value = BandSetupStatus.Running(null)
        scope.launch {
            val glasses = connection.pairSerial.value
            val owned = withContext(ioDispatcher) { store.ownerKeyPem() != null }
            if (glasses == null || !owned) return@launch fail(BandSetupFailure.NO_GLASSES)
            link.release()
            try {
                // A band paired more than once leaves a bond per pairing; the one that answers is the band. A band that
                // forgot this phone answers none of them, so then the band heard nearby is bonded here, as the glasses are.
                val bonded = bondedBands()
                val address = bonded.firstOrNull { reachable(it) }
                    ?: nearby.bandNearby()?.let { nearby.bond(it) }?.takeIf { reachable(it) }
                    ?: return@launch fail(if (bonded.isEmpty()) BandSetupFailure.NOT_PAIRED else BandSetupFailure.NO_ANSWER)
                log.add("Band setup: changing owner on $address")
                val result = changeOwner.run(
                    transport = BluetoothLeTransport(
                        context,
                        address,
                        defaultPsm = Band.PSM,
                        randomAddress = true,
                        ioDispatcher = ioDispatcher
                    ),
                    // No existing key: the band gets one of its own.
                    source = login.source,
                ) { step ->
                    _status.value = BandSetupStatus.Running(step)
                    log.add("Band setup: ${step.words()}")
                }
                // The key Meta's final receipt names is the one the Display's lease hints use; the certificate's is a fallback.
                val publicKey =
                    result.deviceEcPublicKey ?: result.deviceCert?.let(ByteArray::devicePublicKey)
                bands.save(
                    BandRecord(
                        result.serial,
                        address,
                        publicKey,
                        glasses,
                        key = result.keyPem
                    )
                )
                val from =
                    if (result.deviceEcPublicKey != null) "receipt" else if (publicKey != null) "certificate" else "none"
                log.add("Band setup: owner changed. Serial ${result.serial}, device key from $from")
                _status.value = BandSetupStatus.Done(result.serial)
            } catch (failed: BondFailed) {
                fail(
                    when (failed.why) {
                        BondFailed.Why.NO_ANSWER -> BandSetupFailure.NO_ANSWER
                        // The band takes a new phone only while it is in pairing mode, on its charger.
                        BondFailed.Why.REFUSED -> BandSetupFailure.REFUSED
                        BondFailed.Why.BLUETOOTH_OFF -> BandSetupFailure.BLUETOOTH_OFF
                    },
                    failed.why.name,
                )
            } catch (error: Exception) {
                val wrong = error is WrongOwnerError
                fail(
                    if (wrong) BandSetupFailure.WRONG_OWNER else BandSetupFailure.FAILED,
                    error.message ?: error.javaClass.simpleName
                )
            } finally {
                link.hold()
            }
        }
    }

    private fun fail(reason: BandSetupFailure, detail: String = "") {
        log.add("Band setup failed: $reason $detail")
        _status.value = BandSetupStatus.Failed(reason)
    }

    @SuppressLint("MissingPermission")
    private fun bondedBands(): List<String> = runCatching {
        context.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty()
            .filter { it.type != BluetoothDevice.DEVICE_TYPE_CLASSIC && BAND_NAME.containsMatchIn(it.name.orEmpty()) }
            .map { it.address }
    }.getOrDefault(emptyList())

    /** A GATT connection that comes up within a few seconds: this bond is the band's current one. */
    @SuppressLint("MissingPermission")
    private suspend fun reachable(address: String): Boolean {
        val device =
            context.getSystemService(BluetoothManager::class.java)?.adapter?.getRemoteDevice(address)
                ?: return false
        val up = CompletableDeferred<Boolean>()
        val gatt = device.connectGatt(
            context, false,
            object : BluetoothGattCallback() {
                override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                    up.complete(newState == BluetoothProfile.STATE_CONNECTED)
                }
            },
            BluetoothDevice.TRANSPORT_LE,
        ) ?: return false
        return try {
            withTimeoutOrNull(PROBE_MS) { up.await() } == true
        } finally {
            gatt.disconnect()
            gatt.close()
        }
    }

    private companion object {
        const val PROBE_MS = 6_000L
    }
}
