package com.macedonga.visor.data.live

import android.content.Context
import com.macedonga.visor.data.glasses.connection.AwareResult
import com.macedonga.visor.data.glasses.connection.BAND_AUTO
import com.macedonga.visor.data.glasses.connection.BW_20MHZ
import com.macedonga.visor.data.glasses.connection.BW_UNSPECIFIED
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.DefaultWifiNetworkRepository
import com.macedonga.visor.data.glasses.connection.GlassesNetwork
import com.macedonga.visor.data.glasses.connection.JoinResult
import com.macedonga.visor.data.glasses.connection.LastFrequency
import com.macedonga.visor.data.glasses.connection.MT_END_WIFI_SESSION
import com.macedonga.visor.data.glasses.connection.MT_PEER_DEVICE_INFO
import com.macedonga.visor.data.glasses.connection.MT_PEER_GET_INFO
import com.macedonga.visor.data.glasses.connection.PhoneGroup
import com.macedonga.visor.data.glasses.connection.SVC_ATC
import com.macedonga.visor.data.glasses.connection.SVC_PEER_BUILD_INFO
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SessionHost
import com.macedonga.visor.data.glasses.connection.SessionHostFactory
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.glasses.connection.SoftApInfo
import com.macedonga.visor.data.glasses.connection.WifiUnavailable
import com.macedonga.visor.data.glasses.connection.countryCode
import com.macedonga.visor.data.glasses.connection.createSoftAp
import com.macedonga.visor.data.glasses.connection.destroyAware
import com.macedonga.visor.data.glasses.connection.destroyAwareOnceBack
import com.macedonga.visor.data.glasses.connection.isDeviceStateType
import com.macedonga.visor.data.glasses.connection.joinGlasses
import com.macedonga.visor.data.glasses.connection.lanSocketFactory
import com.macedonga.visor.data.glasses.connection.leaveWifi
import com.macedonga.visor.data.glasses.connection.leaveWifiOnceBack
import com.macedonga.visor.data.glasses.connection.parseSoftApInfo
import com.macedonga.visor.data.glasses.connection.phoneWifiMhz
import com.macedonga.visor.data.glasses.connection.radioTakesTurns
import com.macedonga.visor.data.glasses.protocol.SVC_AIRSHIP
import com.macedonga.visor.data.glasses.protocol.SVC_MEDIA_STREAMING_CONTROL
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXError
import com.macedonga.visor.data.glasses.session.LinkStateChanged
import com.macedonga.visor.data.glasses.session.ProtocolError
import com.macedonga.visor.data.glasses.session.ServiceData
import com.macedonga.visor.data.glasses.transport.LinkMeter
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.data.identity.IdentityBundle
import com.macedonga.visor.data.link.AwareLink
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.GlassesLink
import com.macedonga.visor.domain.model.glasses.GlassesTarget
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.media.LiveProblem
import com.macedonga.visor.domain.model.media.LiveWifi
import com.macedonga.visor.domain.model.media.StartStep
import com.macedonga.visor.util.lanReachable
import com.macedonga.visor.util.localNetworkAllowed
import com.macedonga.visor.util.phoneWifiSsid
import com.macedonga.visor.util.wifiDirectAllowed
import com.macedonga.visor.util.wifiIsOn
import java.security.SecureRandom
import java.util.concurrent.ConcurrentHashMap
import javax.net.SocketFactory
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How a Live's bring-up of Wi-Fi shows on its status. A transfer brings Wi-Fi up without one. */
interface LiveWifiReport {
    fun fail(problem: LiveProblem)
    fun failUnlessRestarting(problem: LiveProblem)
    fun step(step: StartStep)
}

/**
 * The Wi-Fi session the Live and transfers run on: the glasses put on the phone's Wi-Fi Direct group, their own
 * network or a shared one, a session opened there with Bluetooth paused meanwhile, kept alive, and torn down again.
 */
class LiveWifiSession(
    private val context: Context,
    private val connection: DefaultGlassesRepository,
    private val store: DefaultOwnedPairsRepository,
    private val hosts: SessionHostFactory,
    private val meter: LinkMeter,
    private val lastFrequency: LastFrequency,
    private val networks: DefaultWifiNetworkRepository? = null,
    private val device: LiveDevice,
    private val appStart: LiveAppStart,
    private val notes: LiveNotes,
    scopes: CoroutineScopes,
    private val ioDispatcher: CoroutineDispatcher,
    private val aware: AwareLink,
) {
    private val scope = scopes.default("LiveWifi")

    /** The session while the Live runs on one: the assistant moves onto it, since Bluetooth is paused. */
    private val _session = MutableStateFlow<DataXConnection?>(null)
    val session: StateFlow<DataXConnection?> = _session.asStateFlow()

    // What the glasses send on the session, for work run there with overWifi.
    private val _data = MutableSharedFlow<ServiceData>(extraBufferCapacity = 256)
    val data: SharedFlow<ServiceData> = _data.asSharedFlow()

    // The DataX error statuses the glasses answer on the session.
    private val _errors = MutableSharedFlow<DataXError>(extraBufferCapacity = 16)
    val errors: SharedFlow<DataXError> = _errors.asSharedFlow()

    /** The session's link dropped, or the glasses stopped answering on it. */
    private val _lost = MutableStateFlow(false)
    val lost: StateFlow<Boolean> = _lost.asStateFlow()

    private var hosted: SoftApAsk? = null
    private var onGlassesNetwork = false
    private var onLanNetwork = false
    private var activeWifi = LiveWifi.DIRECT
    private var activeSsid = ""
    private var glassesNetwork: GlassesNetwork? = null
    // The Wi-Fi Aware run the session is on, when it is.
    private var awareUp: AwareResult.Up? = null

    @Volatile
    private var tearingDown = false

    // The keepalive: the phone is otherwise silent once the stream runs.
    private var keepalive: Job? = null

    @Volatile
    private var keepaliveAnsweredAt = 0L

    // When the session last produced a DataX message of any service.
    @Volatile
    private var messageAt = 0L

    // The session, with what it took to bring it up.
    @Volatile
    private var host: SessionHost? = null
    @Volatile
    private var wifiReady = false
    private var events: Job? = null
    private var group: PhoneGroup? = null
    private var groupBand = BAND_AUTO

    // Services heard on this session outside the known ones, logged once each.
    private val heard = ConcurrentHashMap.newKeySet<Int>()

    /** Whether a session is up, or being brought up. */
    val up: Boolean get() = host != null

    fun clearLost() {
        _lost.value = false
    }

    /** Whether the session up now is the one asked for, so a restart keeps it. */
    fun matches(wifi: LiveWifi, band: Int, ssid: String): Boolean = host != null && !_lost.value && activeWifi == wifi && when (wifi) {
        LiveWifi.DIRECT -> groupBand == band
        LiveWifi.GLASSES -> true
        LiveWifi.NETWORK -> activeSsid.isNotEmpty() && (ssid.isBlank() || activeSsid == ssid.trim())
    }

    /** Run on the session while there is one, else on Bluetooth. */
    fun send(work: suspend (DataXConnection) -> Unit) {
        val host = this.host
        if (host != null) host.submit(work) else connection.submit(work)
    }

    /** Run on the session if there is one; nothing otherwise. */
    fun onSession(work: suspend (DataXConnection) -> Unit) {
        host?.submit(work)
    }

    /** The answer to CreateSoftApNetwork, which comes over Bluetooth. */
    fun onSoftApInfo(payload: ByteArray) {
        hosted?.let { ask -> ask.answer.complete(payload.parseSoftApInfo(ask.ssid, ask.password)) }
    }

    /** The glasses' EndWifiSession, on either link: Wi-Fi goes at once, as in the Meta app, and the session counts as lost. */
    fun onEndWifiSession() {
        if (host == null || tearingDown) return
        say("The glasses ended the Wi-Fi session")
        _lost.value = true
        scope.launch { tearDown() }
    }

    /** Which layer went quiet: the link, the DataX messages on it, or only the video, last heard at [lastFrameAt]. */
    fun quietWords(now: Long, lastFrameAt: Long): String {
        fun ago(t: Long) = if (t == 0L) "never" else "${(now - t) / 1000} s ago"
        return "Last bytes on the Wi-Fi link ${ago(meter.lastRxAt)}, last message ${ago(messageAt)}, " +
            "last keepalive answer ${ago(keepaliveAnsweredAt)}, last frame ${ago(lastFrameAt)}"
    }

    /** Put the glasses on this phone's Wi-Fi Direct group and open a session there. False if it did not work; only a [report] shows why. */
    suspend fun bringUpDirect(band: Int, report: LiveWifiReport?): Boolean {
        when {
            !context.wifiIsOn() -> return false.also { say("Turn on Wi-Fi first"); report?.fail(LiveProblem.WIFI_OFF) }
            !context.wifiDirectAllowed() -> return false.also { say("Allow Wi-Fi Direct first"); report?.fail(LiveProblem.WIFI_DIRECT_DENIED) }
        }
        val (target, bundle) = keyed(report) ?: return false
        if (aware.on && bringUpAware(target, bundle, band, report)) return true
        return try {
            val g = PhoneGroup(context, lastFrequency).also { group = it }
            say("Starting Wi-Fi Direct")
            val mhz = g.create(band)
            groupBand = band
            say("The phone's group is up on $mhz MHz")
            val own = context.phoneWifiMhz()
            if (context.radioTakesTurns(own, mhz)) say("The phone's own Wi-Fi is on $own MHz: its radio takes turns between that and the group")
            var result: JoinResult? = null
            // Fresh out of a group, or of a Wi-Fi firmware restart, they answer INTERNAL_ERROR for up to half a minute.
            for (attempt in 1..JOIN_TRIES) {
                if (attempt > 1) delay(4_000)
                say("Asking the glasses to join ${g.ssid}" + if (attempt > 1) " (try $attempt)" else "")
                val r = connection.joinGlasses(g.ssid, g.passphrase, BW_20MHZ, 45_000)
                if (r == null) {
                    say("The glasses did not answer the Wi-Fi join")
                    break
                }
                if (r.ok) {
                    result = r
                    break
                }
                say("The glasses could not join Wi-Fi Direct (${r.statusName})")
            }
            if (result == null) {
                report?.failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            activeWifi = LiveWifi.DIRECT
            activeSsid = ""
            say("The glasses joined at ${result.address}:${result.port}")
            report?.step(StartStep.GLASSES)
            open(target, bundle, checkNotNull(result.address), result.port, report = report)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi Direct: ${unavailable.message}")
            report?.failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        }
    }

    /**
     * The session over Wi-Fi Aware, where Wi-Fi Direct was asked for. False when none came up over it, with Bluetooth
     * back and the glasses told to stop, for Wi-Fi Direct to go on as ever.
     */
    internal suspend fun bringUpAware(target: GlassesTarget, bundle: IdentityBundle, band: Int, report: LiveWifiReport?): Boolean {
        say("Trying Wi-Fi Aware (experimental)")
        val up = when (val result = aware.open(::say)) {
            is AwareResult.Up -> result
            is AwareResult.Failed -> {
                say("Wi-Fi Aware did not come up: ${result.failure.words}. Wi-Fi Direct instead")
                return false
            }
        }
        awareUp = up
        activeWifi = LiveWifi.DIRECT
        activeSsid = ""
        groupBand = band
        report?.step(StartStep.GLASSES)
        if (open(target, bundle, up.path.host, up.path.port, up.path.sockets, report, quiet = true)) return true
        say("Wi-Fi Aware: no session over it. Wi-Fi Direct instead")
        dropAware(up)
        return false
    }

    // A session over Aware that never opened goes, Bluetooth comes back, and the glasses hear the stop before a join.
    private suspend fun dropAware(up: AwareResult.Up) = withContext(NonCancellable) {
        tearingDown = true
        host?.stop()
        host = null
        events?.cancel()
        events = null
        up.release()
        awareUp = null
        connection.resume()
        connection.destroyAwareOnceBack()
        tearingDown = false
    }

    /** The glasses connected now and their key, or null once the reason is shown. */
    private suspend fun keyed(report: LiveWifiReport?): Pair<GlassesTarget, IdentityBundle>? {
        val target = connection.state.value.target
        if (target == null) {
            report?.fail(LiveProblem.NOT_CONNECTED)
            return null
        }
        val bundle = withContext(ioDispatcher) { store.load(target.serial) }
        if (bundle == null) {
            say("These glasses have no key on this phone")
            report?.fail(LiveProblem.NO_KEY)
            return null
        }
        return target to bundle
    }

    /**
     * The glasses host the network and the phone joins it: their own 2.4 GHz network at 20 MHz, where they keep the
     * width they are asked for. Android asks the person to allow the join. False if it did not work.
     */
    suspend fun bringUpGlassesNetwork(report: LiveWifiReport): Boolean {
        when {
            !context.wifiIsOn() -> return false.also { say("Turn on Wi-Fi first"); report.fail(LiveProblem.WIFI_OFF) }
            !context.localNetworkAllowed() -> return false.also { say("Allow local network access first"); report.fail(LiveProblem.LOCAL_NETWORK_DENIED) }
        }
        val (target, bundle) = keyed(report) ?: return false
        val ssid = "Visor-%04x".format(SecureRandom().nextInt(0x10000))
        val password = PhoneGroup.randomPassword()
        return try {
            val answer = CompletableDeferred<SoftApInfo>().also { hosted = SoftApAsk(it, ssid, password) }
            connection.submit { it.createSoftAp(ssid, password, context.countryCode()) }
            say("Asking the glasses to host a network")
            val info = withTimeoutOrNull(30_000) { answer.await() }
            if (info == null) {
                say("The glasses did not answer")
                report.failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            if (!info.ok) {
                say("The glasses could not host a network (${info.statusName})")
                report.failUnlessRestarting(LiveProblem.JOIN_FAILED)
                return false
            }
            onGlassesNetwork = true
            activeWifi = LiveWifi.GLASSES
            activeSsid = ""
            say("The glasses host ${info.ssid} at ${info.address}:${info.port}; joining it")
            val net = GlassesNetwork(context).also { glassesNetwork = it }
            val network = net.join(info.ssid, info.password)
            // A VPN that apps may not bypass refuses every socket on another network.
            runCatching { network.socketFactory.createSocket().close() }.exceptionOrNull()?.let { refused ->
                say("A VPN on this phone keeps Visor off the glasses' network (${refused.message})")
                report.fail(LiveProblem.VPN)
                return false
            }
            say("The phone is on the glasses' network")
            report.step(StartStep.GLASSES)
            open(target, bundle, checkNotNull(info.address), info.port, network.socketFactory, report)
        } catch (unavailable: WifiUnavailable) {
            say("Wi-Fi: ${unavailable.message}")
            report.failUnlessRestarting(LiveProblem.JOIN_FAILED)
            false
        } finally {
            hosted = null
        }
    }

    /**
     * Put the glasses on a regular Wi-Fi network (LAN/WAN) and open a session directly to their address, leaving the
     * phone on its own network. Uses configured credentials, or looks up the phone's Wi-Fi in the glasses' saved list.
     */
    suspend fun bringUpLanNetwork(configuredSsid: String, configuredPassword: String, open: Boolean, report: LiveWifiReport): Boolean {
        when {
            !context.lanReachable() -> return false.also { say("Turn on Wi-Fi first"); report.fail(LiveProblem.WIFI_OFF) }
            !context.localNetworkAllowed() -> return false.also { say("Allow local network access first"); report.fail(LiveProblem.LOCAL_NETWORK_DENIED) }
        }
        val (target, bundle) = keyed(report) ?: return false
        val phoneSsid = context.phoneWifiSsid()
        val ssid = configuredSsid.ifEmpty { phoneSsid.orEmpty() }
        if (ssid.isEmpty()) {
            say("No Wi-Fi network configured for LAN streaming (and Android did not report the phone's Wi-Fi)")
            report.fail(LiveProblem.NO_NETWORK)
            return false
        }
        val passphrase = when {
            configuredSsid.isNotEmpty() && open -> ""
            configuredSsid.isNotEmpty() && configuredPassword.isNotEmpty() -> configuredPassword
            else -> {
                say("Reading the saved password for $ssid from the glasses")
                networks?.keyOf(ssid) ?: run {
                    say("No password for $ssid: enter it in Live view settings")
                    report.fail(LiveProblem.NO_NETWORK)
                    return false
                }
            }
        }
        val ownMhz = context.phoneWifiMhz()
        if (ownMhz >= 4900 && (phoneSsid == null || phoneSsid == ssid)) {
            say("The phone's Wi-Fi is on $ownMhz MHz; 5 GHz channels 80 MHz wide can stall the glasses' Wi-Fi")
        }
        var result: JoinResult? = null
        var failures = 0
        for (attempt in 1..JOIN_TRIES) {
            if (attempt > 1) delay(4_000)
            say("Asking the glasses to join $ssid" + if (attempt > 1) " (try $attempt)" else "")
            val r = connection.joinGlasses(ssid, passphrase, BW_UNSPECIFIED, 45_000)
            if (r == null) {
                say("The glasses did not answer the Wi-Fi join")
                break
            }
            if (r.ok) {
                result = r
                break
            }
            say("The glasses could not join $ssid (${r.statusName})")
            // Transient Wi-Fi restarts (INTERNAL_ERROR/BUSY) recover over ~30 s; other join failures give up sooner.
            if (!r.retryable) break
            if (!r.transient && ++failures >= LAN_JOIN_TRIES) break
        }
        if (result == null) {
            report.failUnlessRestarting(LiveProblem.JOIN_FAILED)
            return false
        }
        onLanNetwork = true
        activeWifi = LiveWifi.NETWORK
        activeSsid = ssid
        val address = checkNotNull(result.address)
        say("The glasses joined $ssid at $address:${result.port}")
        report.step(StartStep.GLASSES)
        return open(target, bundle, address, result.port, context.lanSocketFactory(), report)
    }

    /** A session with the glasses at [address]:[port] over Wi-Fi, its socket from [sockets] when given. */
    private suspend fun open(
        target: GlassesTarget,
        bundle: IdentityBundle,
        address: String,
        port: Int,
        sockets: SocketFactory? = null,
        report: LiveWifiReport?,
        quiet: Boolean = false,
    ): Boolean {
        heard.clear()
        val host = hosts.create(GlassesTarget(GlassesLink.Wifi(address, port, sockets), target.serial), bundle)
        val ready = CompletableDeferred<Boolean>()
        // Connect first and let go of Bluetooth after: the window to connect is short.
        host.start(scope)
        events = scope.launch {
            host.events.collect { event ->
                when (event) {
                    is LinkStateChanged -> when (event.state) {
                        LinkState.READY -> ready.complete(true)
                        LinkState.LOST, LinkState.DISCONNECTED -> if (!tearingDown) {
                            if (ready.isCompleted) {
                                say("The Wi-Fi link dropped" + if (event.reason.isNotBlank()) ": ${event.reason}" else "")
                                _lost.value = true
                            } else if (event.reason.isNotBlank()) {
                                say("Wi-Fi connect: ${event.reason}")
                            }
                        }
                        else -> Unit
                    }
                    is ServiceData -> {
                        messageAt = System.currentTimeMillis()
                        _data.tryEmit(event)
                        onMessage(event)
                    }
                    is ProtocolError -> say("Wi-Fi: ${event.detail}")
                    is DataXError -> _errors.tryEmit(event)
                    else -> Unit
                }
            }
        }
        this.host = host
        wifiReady = false
        connection.pause(if (report != null) "Paused while the live view runs over Wi-Fi" else "Paused while a transfer runs over Wi-Fi")
        return if (withTimeoutOrNull(45_000) { ready.await() } != true) {
            say("The glasses did not open a session over Wi-Fi")
            if (!quiet) report?.failUnlessRestarting(LiveProblem.SESSION_FAILED)
            false
        } else {
            wifiReady = true
            say("Connected over Wi-Fi")
            keepalive = scope.launch { keepAlive(host) }
            host.submit { _session.value = it }
            true
        }
    }

    private fun onMessage(event: ServiceData) {
        when {
            event.serviceId == SVC_MEDIA_STREAMING_CONTROL -> Unit
            event.serviceId == SVC_ATC && event.messageType == MT_END_WIFI_SESSION -> onEndWifiSession()
            event.serviceId == SVC_PEER_BUILD_INFO && event.messageType == MT_PEER_DEVICE_INFO ->
                keepaliveAnsweredAt = System.currentTimeMillis()
            event.serviceId == SVC_STATUS && event.messageType == SnApp.MT_START_APP_RESPONSE -> appStart.onAnswer(event.payload)
            event.serviceId == SVC_STATUS && event.messageType.isDeviceStateType() -> device.onPush(event.payload)
            // Airship, whose receiver reports for itself; everything else goes in the log, once per service.
            event.serviceId == SVC_STATUS || event.serviceId == SVC_AIRSHIP -> Unit
            // The Display's screencast, which reads its own.
            event.serviceId == SVC_HN_SCREENCAST || event.serviceId == SVC_HN_SCREENCAST_MANAGER -> Unit
            else -> if (heard.add(event.serviceId)) {
                say(
                    "Wi-Fi: service ${event.serviceId} type ${event.messageType}, ${event.payload.size} bytes " +
                        event.payload.toHexString(0, minOf(16, event.payload.size)),
                )
            }
        }
    }

    /**
     * Every 2 s, the empty svc100 announce the glasses always answer with their device info. It keeps
     * traffic flowing from the phone, and an answer missing for 8 s means the session is dead.
     */
    private suspend fun keepAlive(host: SessionHost) {
        keepaliveAnsweredAt = 0
        val since = System.currentTimeMillis()
        var told = false
        while (this.host === host) {
            host.submit { it.sendOnService(SVC_PEER_BUILD_INFO, MT_PEER_GET_INFO, ByteArray(0)) }
            delay(2_000)
            val answered = keepaliveAnsweredAt
            val now = System.currentTimeMillis()
            when {
                // Only an answer that stops counts; a session that never answered may simply not host svc100.
                answered > 0 && now - answered > 8_000 && !_lost.value && this.host === host -> {
                    say("The glasses stopped answering over Wi-Fi (${(now - answered) / 1000} s)")
                    _lost.value = true
                }
                answered == 0L && now - since > 8_000 && !told -> {
                    say("svc100 does not answer over Wi-Fi; the keepalive only sends")
                    told = true
                }
            }
        }
    }

    /** Wi-Fi goes, and Bluetooth comes back. Not cancellable: stopped halfway, it would leave Bluetooth paused. */
    suspend fun tearDown() = withContext(NonCancellable) {
        keepalive?.cancel()
        keepalive = null
        tearingDown = true
        val hadSession = wifiReady
        wifiReady = false
        _session.value = null
        val host = this@LiveWifiSession.host
        this@LiveWifiSession.host = null
        val awareRun = awareUp
        awareUp = null
        var sentLeave = false
        if (host != null) {
            // Leave the network, or close their own, so the next join finds their Wi-Fi free.
            if (hadSession && !_lost.value) {
                val hosting = onGlassesNetwork
                if (awareRun != null) host.submit { it.destroyAware() } else host.submit { it.leaveWifi(hosting) }
                sentLeave = true
                delay(300)
            }
            host.stop()
            events?.cancel()
            events = null
        }
        group?.remove()
        group = null
        glassesNetwork?.leave()
        glassesNetwork = null
        awareRun?.release()
        if (host != null) {
            connection.resume()
            say("Back on Bluetooth")
        }
        // Over Wi-Fi they may not have heard it; ask over Bluetooth so they do not stay stuck on the AP.
        when {
            awareRun != null -> if (!sentLeave) scope.launch { connection.destroyAwareOnceBack() }
            onGlassesNetwork -> scope.launch { connection.leaveWifiOnceBack(host = true) }
            onLanNetwork && !sentLeave -> scope.launch { connection.leaveWifiOnceBack(host = false) }
        }
        onGlassesNetwork = false
        onLanNetwork = false
        activeWifi = LiveWifi.DIRECT
        activeSsid = ""
        tearingDown = false
    }

    private fun say(text: String) = notes.say(text)

    // The answer to CreateSoftApNetwork, with the ssid and password it was asked for.
    private class SoftApAsk(val answer: CompletableDeferred<SoftApInfo>, val ssid: String, val password: String)

    private companion object {
        const val JOIN_TRIES = 8
        const val LAN_JOIN_TRIES = 3
    }
}
