package com.macedonga.visor.data.glasses.transport

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.macedonga.visor.domain.model.glasses.ConnectFailure
import java.io.IOException
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** The GATT service the glasses expose, and the characteristic that holds their L2CAP PSM. */
val META_LE_SERVICE: UUID = UUID.fromString("0000fd5f-0000-1000-8000-00805f9b34fb")
val META_PSM_CHARACTERISTIC: UUID = UUID.fromString("05acbe9f-6f61-4ca9-80bf-c8bbb52991c0")

/** The glasses' usual L2CAP PSM, tried before GATT is read. */
const val META_LE_DEFAULT_PSM: Int = 0x80

/**
 * The byte pipe under AirShield over Bluetooth LE: an L2CAP channel to the bonded glasses at [address], on the LE
 * link the [keeper] holds. The glasses keep it up while folded or charging in the case, when RFCOMM goes quiet.
 */
class BluetoothLeTransport(
    private val context: Context,
    private val address: String,
    private val wireLog: WireLog? = null,
    private val keeper: DefaultLePresenceRepository? = null,
    // The Neural Band's is 129.
    private val defaultPsm: Int = META_LE_DEFAULT_PSM,
    // The band's address is a random one. Dialled without its type, Android takes it for a public address and never
    // finds the band, unless a scan has just heard it.
    private val randomAddress: Boolean = false,
    private val ioDispatcher: CoroutineDispatcher,
) : Transport {

    @Volatile private var socket: BluetoothSocket? = null
    @Volatile private var gatt: BluetoothGatt? = null
    @Volatile private var stream: SduStream? = null

    private val plan = L2capPlan(defaultPsm)

    // The channel that opened last, for a transport without a keeper.
    @Volatile private var opened: L2capTarget? = null

    /** Counts closes, so a connect that was in flight when one happened does not undo it. */
    private val closes = AtomicInteger(0)

    @SuppressLint("MissingPermission")
    override suspend fun connect() {
        close()
        val before = closes.get()
        if (context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            throw TransportConnectException(ConnectFailure.PERMISSION_REFUSED, "Visor may not use Bluetooth yet")
        }
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter
            ?: throw TransportConnectException(ConnectFailure.BLUETOOTH_UNSUPPORTED, "this phone has no Bluetooth")
        if (!adapter.isEnabled) throw TransportConnectException(ConnectFailure.BLUETOOTH_OFF, "Bluetooth is off")
        val device = try {
            if (randomAddress && Build.VERSION.SDK_INT >= 33) adapter.getRemoteLeDevice(address, BluetoothDevice.ADDRESS_TYPE_RANDOM)
            else adapter.getRemoteDevice(address)
        } catch (error: IllegalArgumentException) {
            throw TransportConnectException(ConnectFailure.BAD_ADDRESS, "$address is not a Bluetooth address", error)
        }
        // What opened last time, or the glasses' secure PSM when the keeper has read it; else the usual PSM first:
        // reading it over GATT on a fresh link cost up to 6 s, so it is read only when nothing known opens.
        val known = keeper?.psm
        val remembered = keeper?.opened ?: opened
        val tried = HashSet<L2capTarget>()
        var refused: TransportConnectException? = null
        suspend fun tryAll(targets: List<L2capTarget>): Boolean {
            for (target in targets) {
                if (!tried.add(target)) continue
                keeper?.note("opening ${target.describe()}, LE link ${if (keeper.connected.value) "up" else "down"}")
                try {
                    open(device, target, before)
                    opened = target
                    keeper?.opened = target
                    return true
                } catch (error: TransportConnectException) {
                    if (error.failure == ConnectFailure.PERMISSION_REFUSED) throw error
                    refused = error
                }
            }
            return false
        }
        if (tryAll(plan.targets(remembered, known))) return
        if (known == null) {
            val read = withTimeoutOrNull(GATT_MS) { readPsm(device) }
            if (read != null) {
                keeper?.note("the glasses name $read")
                if (tryAll(plan.targets(remembered, read))) return
            }
        }
        throw checkNotNull(refused)
    }

    @SuppressLint("MissingPermission")
    private suspend fun open(device: BluetoothDevice, target: L2capTarget, before: Int) {
        withContext(ioDispatcher) {
            val opening = try {
                if (target.secure) device.createL2capChannel(target.psm) else device.createInsecureL2capChannel(target.psm)
            } catch (error: SecurityException) {
                throw TransportConnectException(ConnectFailure.PERMISSION_REFUSED, "Visor may not use Bluetooth yet", error)
            }
            // A healthy open takes a fraction of a second; after Visor died with a channel open, Android's own wait is
            // 20 to 30 s for nothing. Closing the socket ends the wait.
            // Whoever flips [settled] first wins: the watchdog closes the socket only if it gets there before the connect
            // ends. It is a coroutine beside the blocking connect, on another of the dispatcher's threads.
            val settled = AtomicBoolean(false)
            val timedOut = AtomicBoolean(false)
            val watchdog = launch {
                delay(L2CAP_OPEN_MS)
                if (!settled.compareAndSet(false, true)) return@launch
                timedOut.set(true)
                runCatching { opening.close() }
            }
            try {
                opening.connect()
                if (!settled.compareAndSet(false, true)) throw IOException("the watchdog closed the socket")
            } catch (error: IOException) {
                runCatching { opening.close() }
                val why = if (timedOut.get()) "no answer in ${L2CAP_OPEN_MS / 1000} s" else error.message
                throw TransportConnectException(ConnectFailure.NO_ANSWER, "the glasses did not open ${target.describe()}: $why", error)
            } finally {
                watchdog.cancel()
            }
            if (closes.get() != before) {
                runCatching { opening.close() }
                throw TransportClosedException("the link was closed while it was opening")
            }
            socket = opening
            stream = SduStream(opening.inputStream, opening.outputStream, wireLog)
        }
    }

    override suspend fun send(frame: ByteArray) {
        withContext(ioDispatcher) { open().send(frame) }
    }

    override suspend fun receive(): ByteArray = withContext(ioDispatcher) { open().receive() }

    override fun handshakeDone() {
        stream?.encrypted = true
    }

    @SuppressLint("MissingPermission")
    override fun close() {
        closes.incrementAndGet()
        stream = null
        socket?.let { runCatching { it.close() } }
        socket = null
        gatt?.let { runCatching { it.close() } }
        gatt = null
    }

    private fun open(): SduStream = stream ?: throw TransportClosedException("not connected")

    /** The PSM from the glasses' GATT characteristic, when the keeper has not read it yet. */
    @SuppressLint("MissingPermission")
    private suspend fun readPsm(device: BluetoothDevice): PsmValues? {
        val result = CompletableDeferred<PsmValues?>()
        val callback = object : BluetoothGattCallback() {
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, newState: Int) {
                if (newState == BluetoothProfile.STATE_CONNECTED) g.discoverServices() else if (newState == BluetoothProfile.STATE_DISCONNECTED) result.complete(null)
            }

            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
                val characteristic = g.getService(META_LE_SERVICE)?.getCharacteristic(META_PSM_CHARACTERISTIC)
                if (characteristic == null || !g.readCharacteristic(characteristic)) result.complete(null)
            }

            override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, value: ByteArray, status: Int) {
                result.complete(if (status == BluetoothGatt.GATT_SUCCESS) PsmValues.parse(value) else null)
            }

            @Deprecated("Before Android 13 the value comes on the characteristic.")
            @Suppress("DEPRECATION")
            override fun onCharacteristicRead(g: BluetoothGatt, characteristic: BluetoothGattCharacteristic, status: Int) {
                result.complete(if (status == BluetoothGatt.GATT_SUCCESS) characteristic.value?.let(PsmValues::parse) else null)
            }
        }
        gatt = device.connectGatt(context, false, callback, BluetoothDevice.TRANSPORT_LE)
        return result.await()
    }

    private companion object {
        const val GATT_MS = 6_000L
        const val L2CAP_OPEN_MS = 8_000L
    }
}

private fun L2capTarget.describe(): String = "${if (secure) "secure" else "insecure"} L2CAP psm $psm"

/**
 * LE first, as the Meta app: the glasses keep that link folded and in the case, so the session lives through their
 * sleep and everything they say about hinge and charging arrives on it. RFCOMM only while no LE link is held, or
 * when the glasses refuse the channel. The session above never knows which; [onLe] says.
 */
class LeFirstTransport(
    private val le: Transport,
    private val rfcomm: Transport,
    private val keeper: DefaultLePresenceRepository,
    private val onLe: (Boolean) -> Unit = {},
) : Transport {
    @Volatile private var active: Transport? = null

    override suspend fun connect() {
        // The held link comes up a few seconds after the service starts: worth waiting for.
        if (withTimeoutOrNull(LE_WAIT_MS) { keeper.connected.first { it } } != null) {
            try {
                le.connect()
                active = le
                onLe(true)
                keeper.note("session over L2CAP")
                return
            } catch (refused: TransportConnectException) {
                keeper.note("L2CAP refused, trying RFCOMM: ${refused.message}")
            }
        }
        rfcomm.connect()
        active = rfcomm
        onLe(false)
        keeper.note("session over RFCOMM")
    }

    override suspend fun send(frame: ByteArray) = (active ?: throw TransportClosedException("not connected")).send(frame)

    override suspend fun receive(): ByteArray = (active ?: throw TransportClosedException("not connected")).receive()

    override fun handshakeDone() {
        active?.handshakeDone()
    }

    override fun close() {
        active = null
        le.close()
        rfcomm.close()
    }

    private companion object {
        const val LE_WAIT_MS = 8_000L
    }
}
