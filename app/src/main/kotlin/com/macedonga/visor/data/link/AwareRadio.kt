package com.macedonga.visor.data.link

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.aware.AttachCallback
import android.net.wifi.aware.AwarePairingConfig
import android.net.wifi.aware.Characteristics
import android.net.wifi.aware.DiscoverySessionCallback
import android.net.wifi.aware.PeerHandle
import android.net.wifi.aware.SubscribeConfig
import android.net.wifi.aware.SubscribeDiscoverySession
import android.net.wifi.aware.WifiAwareManager
import android.net.wifi.aware.WifiAwareNetworkInfo
import android.net.wifi.aware.WifiAwareNetworkSpecifier
import android.net.wifi.aware.WifiAwareSession
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.annotation.RequiresApi
import com.macedonga.visor.data.glasses.connection.AwarePath
import com.macedonga.visor.data.glasses.connection.AwarePlan
import com.macedonga.visor.data.glasses.connection.AwareRadio
import java.security.SecureRandom
import kotlin.coroutines.resume
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.suspendCancellableCoroutine

/** The phone's radio for a Wi-Fi Aware run, made fresh for each. */
fun interface AwareRadios {
    fun create(note: (String) -> Unit): AwareRadio
}

/** A phone where Wi-Fi Aware cannot run at all, for [why]. */
class NoAwareRadio(private val why: String) : AwareRadio {
    override fun unsupported() = why
    override suspend fun attach() = false
    override suspend fun discover(serviceName: String): ByteArray? = null
    override suspend fun pair(pin: String) = false
    override suspend fun connect(plan: AwarePlan, passphrase: String?): AwarePath? = null
    override fun close() = Unit
}

/** The phone's radio for each run: Android 14 is the first with Aware pairing. */
class AndroidAwareRadios(private val context: Context) : AwareRadios {
    override fun create(note: (String) -> Unit): AwareRadio =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) AndroidAwareRadio(context, note) else NoAwareRadio("it needs Android 14")
}

/**
 * Android's Wi-Fi Aware as the glasses' subscriber: an active subscribe, bootstrapping as the keypad to their PIN
 * display, PASN pairing with the PIN, then a data path over which the glasses' port is reached.
 */
// Nearby devices is checked in unsupported(), before any of it runs.
@SuppressLint("MissingPermission")
@RequiresApi(Build.VERSION_CODES.UPSIDE_DOWN_CAKE)
class AndroidAwareRadio(private val context: Context, private val note: (String) -> Unit) : AwareRadio {
    private val manager: WifiAwareManager? = context.getSystemService(WifiAwareManager::class.java)
    private val connectivity: ConnectivityManager = context.getSystemService(ConnectivityManager::class.java)
    private val handler = Handler(looper)
    private val events = Channel<Event>(Channel.UNLIMITED)

    @Volatile private var session: WifiAwareSession? = null
    @Volatile private var subscribed: SubscribeDiscoverySession? = null
    @Volatile private var peer: PeerHandle? = null
    @Volatile private var network: ConnectivityManager.NetworkCallback? = null

    override fun unsupported(): String? {
        val m = manager
        return when {
            !context.packageManager.hasSystemFeature(PackageManager.FEATURE_WIFI_AWARE) || m == null -> "no Wi-Fi Aware"
            context.checkSelfPermission(Manifest.permission.NEARBY_WIFI_DEVICES) != PackageManager.PERMISSION_GRANTED -> "Nearby devices is not allowed"
            !m.isAvailable -> "Wi-Fi Aware is unavailable just now: Wi-Fi off, or a hotspot or another Wi-Fi link in the way"
            m.characteristics?.isAwarePairingSupported != true -> "no Wi-Fi Aware pairing"
            else -> null
        }
    }

    override suspend fun attach(): Boolean {
        val m = manager ?: return false
        return suspendCancellableCoroutine { waiting ->
            m.attach(
                object : AttachCallback() {
                    override fun onAttached(attached: WifiAwareSession) {
                        session = attached
                        if (waiting.isActive) waiting.resume(true) else attached.close()
                    }

                    override fun onAttachFailed() {
                        if (waiting.isActive) waiting.resume(false)
                    }
                },
                handler,
            )
        }
    }

    override suspend fun discover(serviceName: String): ByteArray? {
        val s = session ?: return null
        val pairing = AwarePairingConfig.Builder()
            .setPairingSetupEnabled(true)
            .setPairingCacheEnabled(false)
            .setPairingVerificationEnabled(false)
            .setBootstrappingMethods(AwarePairingConfig.PAIRING_BOOTSTRAPPING_PIN_CODE_KEYPAD)
            .build()
        val config = SubscribeConfig.Builder()
            .setServiceName(serviceName)
            .setSubscribeType(SubscribeConfig.SUBSCRIBE_TYPE_ACTIVE)
            .setTerminateNotificationEnabled(true)
            .setPairingConfig(pairing)
            .build()
        s.subscribe(config, Callbacks(), handler)
        while (true) {
            when (val event = events.receive()) {
                is Event.Started -> subscribed = event.session
                is Event.Found -> {
                    peer = event.peer
                    note("Wi-Fi Aware: service info ${event.info.toHexString()}")
                    return event.info
                }
                is Event.Failed -> return null.also { note("Wi-Fi Aware: ${event.what}") }
                else -> Unit
            }
        }
    }

    override suspend fun pair(pin: String): Boolean {
        val s = subscribed ?: return false
        val p = peer ?: return false
        s.initiateBootstrappingRequest(p, AwarePairingConfig.PAIRING_BOOTSTRAPPING_PIN_CODE_KEYPAD)
        while (true) {
            when (val event = events.receive()) {
                is Event.Bootstrapped -> {
                    note("Wi-Fi Aware: bootstrapped, method ${event.method}")
                    s.initiatePairingRequest(p, alias(), Characteristics.WIFI_AWARE_CIPHER_SUITE_NCS_PK_PASN_128, pin)
                }
                is Event.Paired -> return true.also { note("Wi-Fi Aware: paired as ${event.alias}") }
                is Event.Failed -> return false.also { note("Wi-Fi Aware: ${event.what}") }
                else -> Unit
            }
        }
    }

    override suspend fun connect(plan: AwarePlan, passphrase: String?): AwarePath? {
        val s = subscribed ?: return null
        val p = peer ?: return null
        val specifier = WifiAwareNetworkSpecifier.Builder(s, p).apply { if (passphrase != null) setPskPassphrase(passphrase) }.build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE)
            .setNetworkSpecifier(specifier)
            .build()
        return suspendCancellableCoroutine { waiting ->
            var address: WifiAwareNetworkInfo? = null
            var iface: String? = null
            fun ready(on: Network) {
                val info = address ?: return
                val ipv6 = info.peerIpv6Addr ?: return
                val text = ipv6.hostAddress ?: return
                // Link-local needs its interface; Android adds it when it knows it.
                val host = if ('%' in text) text else "$text%${iface ?: return}"
                val port = info.port.takeIf { it > 0 } ?: plan.port
                note("Wi-Fi Aware: the glasses' data path address $host, port ${if (info.port > 0) "$port from them" else "$port, ours"}")
                if (waiting.isActive) waiting.resume(AwarePath(host, port, on.socketFactory))
            }
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onCapabilitiesChanged(on: Network, caps: NetworkCapabilities) {
                    address = caps.transportInfo as? WifiAwareNetworkInfo ?: address
                    ready(on)
                }

                override fun onLinkPropertiesChanged(on: Network, link: LinkProperties) {
                    iface = link.interfaceName
                    ready(on)
                }

                override fun onUnavailable() {
                    note("Wi-Fi Aware: Android has no data path to give")
                    if (waiting.isActive) waiting.resume(null)
                }

                override fun onLost(on: Network) = note("Wi-Fi Aware: the data path went")
            }
            network = callback
            connectivity.requestNetwork(request, callback, handler)
        }
    }

    override fun close() {
        network?.let { runCatching { connectivity.unregisterNetworkCallback(it) } }
        network = null
        subscribed?.let { runCatching { it.close() } }
        subscribed = null
        session?.let { runCatching { it.close() } }
        session = null
        peer = null
        events.close()
    }

    private inner class Callbacks : DiscoverySessionCallback() {
        override fun onSubscribeStarted(started: SubscribeDiscoverySession) {
            events.trySend(Event.Started(started))
        }

        override fun onSessionConfigFailed() {
            events.trySend(Event.Failed("Android would not subscribe"))
        }

        override fun onSessionTerminated() {
            events.trySend(Event.Failed("the subscribe ended"))
        }

        override fun onServiceDiscovered(found: PeerHandle, info: ByteArray?, filter: MutableList<ByteArray>?) {
            events.trySend(Event.Found(found, info ?: ByteArray(0)))
        }

        override fun onServiceLost(lost: PeerHandle, reason: Int) = note("Wi-Fi Aware: lost the glasses' service, reason $reason")

        override fun onBootstrappingSucceeded(on: PeerHandle, method: Int) {
            events.trySend(Event.Bootstrapped(method))
        }

        override fun onBootstrappingFailed(on: PeerHandle) {
            events.trySend(Event.Failed("bootstrapping failed"))
        }

        override fun onPairingSetupSucceeded(on: PeerHandle, alias: String) {
            events.trySend(Event.Paired(alias))
        }

        override fun onPairingSetupFailed(on: PeerHandle) {
            events.trySend(Event.Failed("pairing setup failed"))
        }
    }

    private sealed interface Event {
        class Started(val session: SubscribeDiscoverySession) : Event
        class Found(val peer: PeerHandle, val info: ByteArray) : Event
        class Bootstrapped(val method: Int) : Event
        class Paired(val alias: String) : Event
        class Failed(val what: String) : Event
    }

    private companion object {
        // Aware answers on a thread of its own, as Wi-Fi Direct does.
        val looper by lazy { HandlerThread("visor-aware").apply { start() }.looper }

        fun alias() = "visor-%04x".format(SecureRandom().nextInt(0x10000))
    }
}
