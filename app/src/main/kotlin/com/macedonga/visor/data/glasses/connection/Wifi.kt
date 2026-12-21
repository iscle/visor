package com.macedonga.visor.data.glasses.connection

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pGroup
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.HandlerThread
import android.os.Looper
import android.telephony.TelephonyManager
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.toBytes
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.oculus.atc.JoinAccessPointResult
import com.macedonga.visor.data.proto.oculus.atc.NetworkAddress
import com.macedonga.visor.data.proto.oculus.atc.SoftApNetworkInfo
import com.macedonga.visor.data.proto.oculus.atc.createSoftApNetwork
import com.macedonga.visor.data.proto.oculus.atc.joinAccessPoint
import com.macedonga.visor.data.proto.oculus.atc.softApCredentials
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.ImportFailure
import com.macedonga.visor.domain.util.runSuspendCatching
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import javax.net.SocketFactory
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** svc10, ATC LinkManager2: moves the glasses onto a network. */
const val SVC_ATC = 10
private const val MT_JOIN_ACCESS_POINT = 0x1010
private const val MT_JOIN_ACCESS_POINT_RESULT = 0x1011

/** LeaveAccessPoint, empty: the glasses drop off the network they joined. */
const val MT_LEAVE_ACCESS_POINT = 0x1012

/** EndWifiSession, empty, from the glasses: they end the Wi-Fi session, and the Meta app tears Wi-Fi down at once. */
const val MT_END_WIFI_SESSION = 0x1016

/** Off the Wi-Fi the glasses are on: close their own network when they [host] it, else leave the one they joined. */
suspend fun DataXConnection.leaveWifi(host: Boolean) {
    runSuspendCatching { sendOnService(SVC_ATC, if (host) MT_DESTROY_SOFT_AP else MT_LEAVE_ACCESS_POINT, ByteArray(0)) }
}

/**
 * [DataXConnection.leaveWifi] over Bluetooth, once it is back from a pause: a submit before then has no session to go
 * on. Nothing if it is not back within [waitMs].
 */
suspend fun DefaultGlassesRepository.leaveWifiOnceBack(host: Boolean, waitMs: Long = BLUETOOTH_BACK_MS) {
    withTimeoutOrNull(waitMs) { state.first { it.link == LinkState.READY } } ?: return
    submit { it.leaveWifi(host) }
}

private const val BLUETOOTH_BACK_MS = 30_000L

/** Link type 7, HIGH: what media is registered as, and what gets 4096-byte chunks on Wi-Fi. */
const val LINK_WIFI = 7

/** Media cannot come over Wi-Fi this time, for [message]. */
class WifiUnavailable(message: String, val kind: ImportFailure.Kind = ImportFailure.Kind.WIFI_FAILED) : Exception(message)

class JoinResult(val status: Int, val address: String?, val port: Int) {
    val ok: Boolean get() = status == 1 && !address.isNullOrEmpty() && port > 0
    val statusName: String get() = JOIN_STATUS.getOrElse(status) { "status $status" }
    /** True when trying again shortly can help, not on bad input, disabled Wi-Fi, or throttling. */
    val retryable: Boolean get() = status == 2 || status == 3 || status == 6 || status == 8
    /** True after a Wi-Fi firmware restart or busy radio, which recovers over ~30 s. */
    val transient: Boolean get() = status == 2 || status == 8
}

private val JOIN_STATUS = listOf(
    "UNKNOWN", "SUCCESS", "INTERNAL_ERROR", "JOIN_FAILED", "UNAVAILABLE", "BAD_INPUT", "TIMED_OUT",
    "CANCELLED", "BUSY", "WIFI_NOT_ENABLED", "THROTTLED_THERMAL", "THROTTLED_LOW_BATTERY",
)

/** JoinAccessPoint's bandwidth, the ATC Bandwidth enum. */
const val BW_UNSPECIFIED = 0
const val BW_20MHZ = 1
const val BW_40MHZ = 2
const val BW_80MHZ = 3

/**
 * JoinAccessPoint: put the glasses on [ssid]. A phone-owned group is an ordinary WPA2 access point
 * to them; JoinWifiDirectGroup has never worked. The uuid must be v4 or they answer status 2.
 * [bandwidth] is what the Meta app sends, but joining they take the access point's width anyway:
 * the glasses' ATC applies it only to a SoftAP of their own.
 */
private suspend fun joinAccessPoint(connection: DataXConnection, ssid: String, passphrase: String, bandwidth: Int = BW_UNSPECIFIED) {
    val join = joinAccessPoint {
        this.ssid = ssid
        if (passphrase.isNotEmpty()) this.passphrase = passphrase
        uuid = UUID.randomUUID().toBytes().toByteString()
        if (bandwidth != BW_UNSPECIFIED) this.bandwidthValue = bandwidth
    }
    connection.sendOnService(SVC_ATC, MT_JOIN_ACCESS_POINT, join.toByteArray())
}

/** Pick a reachable address: IPv4 first, else non-link-local IPv6, else first. */
private fun pickAddress(addresses: List<NetworkAddress>): String? {
    val all = addresses.map { it.data.toStringUtf8().substringBefore('/').trim() }.filter { it.isNotEmpty() }
    return all.firstOrNull { '.' in it && ':' !in it }
        ?: all.firstOrNull { !it.startsWith("fe80:", ignoreCase = true) }
        ?: all.firstOrNull()
}

/** JoinAccessPoint and its answer; null if none came in [timeoutMs]. [before] runs first, on the same turn. */
suspend fun DefaultGlassesRepository.joinGlasses(
    ssid: String,
    passphrase: String,
    bandwidth: Int = BW_UNSPECIFIED,
    timeoutMs: Long,
    before: suspend (DataXConnection) -> Unit = {},
): JoinResult? = withTimeoutOrNull(timeoutMs) {
    serviceData
        .onSubscription { submit { before(it); joinAccessPoint(it, ssid, passphrase, bandwidth) } }
        .first { it.serviceId == SVC_ATC && it.messageType == MT_JOIN_ACCESS_POINT_RESULT }
        .let { JoinAccessPointResult.parseFrom(it.payload) }
        .let { JoinResult(it.statusValue, pickAddress(it.addressesList), it.portNumber) }
}

private const val MT_CREATE_SOFT_AP = 0x1000
const val MT_SOFT_AP_INFO = 0x1001
const val MT_DESTROY_SOFT_AP = 0x1002
private const val BAND_SOFT_AP_2GHZ = 1
private const val SOFT_AP_CHANNEL = 6
// Where the glasses listen on every network they are on.
private const val GLASSES_PORT = 20203

/** The network the glasses host, with what they left out filled in. */
class SoftApInfo(val status: Int, val address: String?, val port: Int, val ssid: String, val password: String) {
    val ok: Boolean get() = status == 1 && !address.isNullOrEmpty() && ssid.isNotEmpty()
    val statusName: String get() = SOFT_AP_STATUS.getOrElse(status) { "status $status" }
}

private val SOFT_AP_STATUS = listOf("UNKNOWN", "SUCCESS", "INTERNAL_ERROR", "START_AP_FAILED", "GET_IP_FAILED")

/**
 * CreateSoftApNetwork: the glasses host a network of their own, 2.4 GHz on channel 6 at 20 MHz. It is the one
 * mode where they take the width they are asked for; joining a network they take its width.
 */
suspend fun DataXConnection.createSoftAp(ssid: String, password: String, country: String) {
    val create = createSoftApNetwork {
        bandValue = BAND_SOFT_AP_2GHZ
        channel = SOFT_AP_CHANNEL
        this.countryCode = country
        uuid = UUID.randomUUID().toBytes().toByteString()
        credentials = softApCredentials { this.ssid = ssid; this.password = password }
        bandwidthValue = BW_20MHZ
    }
    this.sendOnService(SVC_ATC, MT_CREATE_SOFT_AP, create.toByteArray())
}

/** Their reply; the credentials they used, else [ssid] and [password], and port 20203 when they leave it out. */
fun ByteArray.parseSoftApInfo(ssid: String, password: String): SoftApInfo {
    val info = SoftApNetworkInfo.parseFrom(this)
    return SoftApInfo(
        info.statusValue, pickAddress(info.addressesList), info.portNumber.takeIf { it > 0 } ?: GLASSES_PORT,
        info.credentials.ssid.ifEmpty { ssid }, info.credentials.password.ifEmpty { password },
    )
}

/**
 * The phone on the glasses' own network, beside its own and not in place of it: Android asks the person to allow
 * the join, and the network carries no internet, so the phone keeps its own for everything else.
 */
class GlassesNetwork(private val context: Context) {
    private var callback: ConnectivityManager.NetworkCallback? = null

    suspend fun join(ssid: String, password: String, timeoutMs: Int = 60_000): Network = suspendCancellableCoroutine { waiting ->
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val specifier = WifiNetworkSpecifier.Builder().setSsid(ssid).setWpa2Passphrase(password).build()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .setNetworkSpecifier(specifier)
            .build()
        val answered = AtomicBoolean(false)
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (answered.compareAndSet(false, true)) waiting.resume(network)
            }

            override fun onUnavailable() {
                if (answered.compareAndSet(false, true)) waiting.resumeWithException(WifiUnavailable("the phone did not join the glasses' network"))
            }
        }
        callback = cb
        manager.requestNetwork(request, cb, timeoutMs)
        waiting.invokeOnCancellation { leave() }
    }

    fun leave() {
        val cb = callback ?: return
        callback = null
        runCatching { context.getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(cb) }
    }
}

/** The country code the glasses' network starts with: the mobile network's, else the phone's region. */
fun Context.countryCode(): String =
    this.getSystemService(TelephonyManager::class.java)?.networkCountryIso?.uppercase()?.takeIf { it.length == 2 }
        ?: Locale.getDefault().country.takeIf { it.length == 2 } ?: "US"

/**
 * Socket factory for reaching the glasses on a regular Wi-Fi network. Null uses the phone's default route
 * (Wi-Fi with internet, Ethernet, or VPN); when the phone is on an offline Wi-Fi while cellular is default,
 * this binds to the Wi-Fi network so local addresses stay reachable.
 */
@Suppress("DEPRECATION")
fun Context.lanSocketFactory(): SocketFactory? {
    val cm = this.getSystemService(ConnectivityManager::class.java) ?: return null
    val active = cm.activeNetwork?.let(cm::getNetworkCapabilities)
    if (active != null && (
            active.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
                active.hasTransport(NetworkCapabilities.TRANSPORT_VPN) ||
                active.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
            )
    ) {
        return null
    }
    val wifi = cm.allNetworks.firstOrNull { net ->
        val caps = cm.getNetworkCapabilities(net)
        caps != null && caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
    } ?: return null
    return wifi.socketFactory.takeIf { runCatching { it.createSocket().close() }.isSuccess }
}

/** The frequency of the network the phone itself is on, or 0. */
@Suppress("DEPRECATION")
fun Context.phoneWifiMhz(): Int = this.getSystemService(WifiManager::class.java)?.connectionInfo?.frequency?.takeIf { it > 0 } ?: 0

/**
 * Whether the phone's radio takes turns between its own network on [own] and a group on [group] MHz: two channels
 * of one band always, and of two bands on a phone that cannot use both at once. The group then misses the glasses'
 * frames whenever the radio is away, and a moving pair loses the link.
 */
fun Context.radioTakesTurns(own: Int, group: Int): Boolean {
    if (own <= 0 || own == group) return false
    if ((own < 3000) == (group < 3000)) return true
    return Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE || this.getSystemService(WifiManager::class.java)?.isDualBandSimultaneousSupported != true
}

private const val ALPHABET = "abcdefghijkmnopqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ23456789"

/** The Wi-Fi Direct group's band, as [PhoneGroup.create] takes it. */
const val BAND_AUTO = 0
const val BAND_2GHZ = 2
const val BAND_5GHZ = 5

/**
 * Where the last Wi-Fi Direct group went up. The glasses look for the group on the channel they last joined it on and
 * answer INTERNAL_ERROR for half a minute before they scan further, so each group goes up where the last one was when
 * Android allows it. The phone's own network's channel comes first: there the radio never has to leave the group.
 */
@Singleton
class LastFrequency @Inject constructor(stores: Stores) {
    private val saved = stores.part(Shelf.SETTINGS, "wifi_direct_mhz", 0)
    var mhz: Int
        get() = saved.value
        set(value) = saved.update { value }
}

/** A Wi-Fi Direct group this phone owns, the way the Meta app does it. The glasses only join. */
class PhoneGroup(private val context: Context, private val lastFrequency: LastFrequency, private val note: (String) -> Unit = {}) {
    /** What the glasses are told to join: ours, or Android's own when it would only make one of its own. */
    var ssid = randomName()
        private set
    var passphrase: String = randomPassword()
        private set

    private val manager: WifiP2pManager? = context.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null

    /**
     * [band] [BAND_2GHZ] or [BAND_5GHZ] pins the group to 2.4 or 5 GHz; [BAND_AUTO] lets the phone choose. Returns the
     * frequency in MHz. A dropped channel or a group a killed run left up can make the first try fail, so a fresh
     * channel tries again, and last Android makes a group with a name and password of its own.
     */
    @SuppressLint("MissingPermission")
    suspend fun create(band: Int = BAND_AUTO): Int {
        val m = manager ?: throw WifiUnavailable("this phone has no Wi-Fi Direct")
        val last = context.phoneWifiMhz().takeIf { inBand(it, band) } ?: lastFrequency.mhz.takeIf { inBand(it, band) } ?: 0
        var why = ""
        var answered = false
        // Frequencies a try failed on: the next goes elsewhere, as the Meta app's retries do.
        val failed = mutableSetOf<Int>()
        for (attempt in 0 until ATTEMPTS) {
            channel?.close()
            val ch = m.initialize(context, p2pLooper) { note("Wi-Fi Direct: Android dropped the channel") }
                ?: throw WifiUnavailable("Wi-Fi Direct would not start")
            channel = ch
            val state = withTimeoutOrNull(P2P_MILLIS) { suspendCancellableCoroutine { cont -> m.requestP2pState(ch) { cont.resume(it) } } }
            note("Wi-Fi Direct try ${attempt + 1}: state ${when (state) { null -> "no answer"; WifiP2pManager.WIFI_P2P_STATE_ENABLED -> "on"; else -> "off" }}")
            if (state != null) answered = true
            if (state == WifiP2pManager.WIFI_P2P_STATE_DISABLED) {
                why = "Wi-Fi Direct is off on this phone"
                delay(RETRY_MILLIS)
                continue
            }
            // A group left up answers "removed" at once and goes a moment later; creating before it has gone fails.
            val removed = act { m.removeGroup(ch, it) }
            note("Wi-Fi Direct try ${attempt + 1}: old group ${if (removed == null) "removed" else reason(removed)}")
            if (removed == null) {
                for (i in 0 until 12) {
                    groupInfo(m, ch) ?: break
                    delay(250)
                }
            }
            val own = attempt == ATTEMPTS - 1
            val mhz = frequency(band, if (attempt == 0) last else 0, failed)
            val refused = if (own) act { m.createGroup(ch, it) } else act { m.createGroup(ch, config(band, mhz), it) }
            val which = if (own) "Android's own group" else "our group" + if (mhz > 0) " on $mhz MHz" else ""
            note("Wi-Fi Direct try ${attempt + 1}: $which ${if (refused == null) "accepted" else reason(refused)}")
            if (refused == null) {
                // createGroup only accepts the request; the group is up once it reports an owner.
                var up: WifiP2pGroup? = null
                for (i in 0 until 40) {
                    up = groupInfo(m, ch)?.takeIf { it.isGroupOwner }
                    if (up != null) break
                    delay(250)
                }
                when {
                    up == null -> why = "the group never came up".also { if (mhz > 0) failed += mhz }
                    // Android's own group takes no band, and a Live at 5 GHz crashes the glasses' Wi-Fi in seconds.
                    !inBand(up.frequency, band) -> why = "the group came up on ${up.frequency} MHz".also { failed += up.frequency }
                    else -> {
                        if (own) {
                            ssid = up.networkName
                            passphrase = up.passphrase
                        }
                        lastFrequency.mhz = up.frequency
                        return up.frequency
                    }
                }
                note("Wi-Fi Direct try ${attempt + 1}: $why")
            } else {
                if (refused != NO_ANSWER) answered = true
                why = reason(refused)
                if (mhz > 0) failed += mhz
            }
            delay(RETRY_MILLIS)
        }
        // A group left up on the wrong band, or late, goes with the channel.
        channel?.let { ch ->
            if (answered) act { m.removeGroup(ch, it) }
            ch.close()
        }
        channel = null
        throw WifiUnavailable(
            "the phone would not create a Wi-Fi Direct group ($why)",
            if (answered) ImportFailure.Kind.WIFI_FAILED else ImportFailure.Kind.WIFI_STUCK,
        )
    }

    private suspend fun groupInfo(m: WifiP2pManager, ch: WifiP2pManager.Channel): WifiP2pGroup? =
        withTimeoutOrNull(P2P_MILLIS) { suspendCancellableCoroutine<WifiP2pGroup?> { cont -> m.requestGroupInfo(ch) { cont.resume(it) } } }

    // A frequency and a band are exclusive in the builder.
    private fun config(band: Int, mhz: Int) = WifiP2pConfig.Builder().setNetworkName(ssid).setPassphrase(passphrase).apply {
        when {
            mhz > 0 -> setGroupOperatingFrequency(mhz)
            band == BAND_2GHZ -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ)
            band == BAND_5GHZ -> setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_5GHZ)
        }
    }.build()

    private fun inBand(mhz: Int, band: Int) = when (band) {
        BAND_2GHZ -> mhz in 2400..2500
        BAND_5GHZ -> mhz in 4900..5900
        else -> mhz > 0
    }

    suspend fun remove() {
        val m = manager ?: return
        val ch = channel ?: return
        act { m.removeGroup(ch, it) }
        ch.close()
        channel = null
    }

    companion object {
        private const val ATTEMPTS = 3
        private const val RETRY_MILLIS = 1_000L
        private const val LETTERS = "abcdefghijklmnopqrstuvwxyz"

        // Channels 6, 1 and 11, then 149 and 36: where a try goes once one has failed.
        private val CHANNELS_2GHZ = listOf(2437, 2412, 2462)
        private val CHANNELS_5GHZ = listOf(5745, 5180)

        /** A group name as the Meta app makes one, DIRECT- and four random letters, with Visor's tag. */
        fun randomName(): String =
            SecureRandom().let { r -> "DIRECT-Vi-" + (1..4).map { LETTERS[r.nextInt(LETTERS.length)] }.joinToString("") }

        /**
         * The frequency to ask for: [wanted] unless a try failed there, else the first channel of [band] none failed on.
         * 0 leaves it to Android's choice within the band.
         */
        fun frequency(band: Int, wanted: Int, failed: Set<Int>): Int {
            if (wanted > 0 && wanted !in failed) return wanted
            if (failed.isEmpty()) return 0
            val channels = when (band) {
                BAND_2GHZ -> CHANNELS_2GHZ
                BAND_5GHZ -> CHANNELS_5GHZ
                else -> CHANNELS_2GHZ + CHANNELS_5GHZ
            }
            return channels.firstOrNull { it !in failed } ?: 0
        }

        /** A Wi-Fi password of 20 random letters and digits. */
        fun randomPassword(): String =
            SecureRandom().let { r -> (1..20).map { ALPHABET[r.nextInt(ALPHABET.length)] }.joinToString("") }

        private fun reason(code: Int) = when (code) {
            NO_ANSWER -> "Android did not answer"
            WifiP2pManager.P2P_UNSUPPORTED -> "unsupported"
            WifiP2pManager.BUSY -> "busy"
            WifiP2pManager.ERROR -> "internal error"
            else -> "error $code"
        }
    }
}

/** Wi-Fi Direct answers on a thread of its own, so nothing on the main thread can hold them up. */
private val p2pLooper: Looper by lazy { HandlerThread("visor-p2p").apply { start() }.looper }

/** A WifiP2pManager call: null on success, else its failure reason; NO_ANSWER past P2P_MILLIS, since a dropped channel never calls back. */
private suspend fun act(call: (WifiP2pManager.ActionListener) -> Unit): Int? {
    val answer = withTimeoutOrNull(P2P_MILLIS) {
        suspendCancellableCoroutine<Int> { cont ->
            call(
                object : WifiP2pManager.ActionListener {
                    override fun onSuccess() = cont.resume(SUCCESS)
                    override fun onFailure(reason: Int) = cont.resume(reason)
                },
            )
        }
    } ?: return NO_ANSWER
    return answer.takeIf { it != SUCCESS }
}

private const val SUCCESS = Int.MIN_VALUE
private const val P2P_MILLIS = 8_000L
private const val NO_ANSWER = -1
