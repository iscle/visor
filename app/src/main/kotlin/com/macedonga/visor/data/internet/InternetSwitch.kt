package com.macedonga.visor.data.internet

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SessionWatcher
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.internetswitch.CompanionInternetState
import com.macedonga.visor.data.proto.meta.internetswitch.companionInternetState
import com.macedonga.visor.data.proto.meta.wearable.sdk.datax.ping.pingResult
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * svc41108, internet_switch: how the phone's internet is (type 3): connected, metered, and its DNS servers. The Display
 * takes the state only on the phone's channel, which the phone opens on every connect, as Meta's app does, and writes
 * again whenever its network changes. The Display may also ask on a channel of its own (type 6). It keeps its apps off
 * the phone's internet until it hears the phone is connected.
 */
@Singleton
class InternetSwitch @Inject constructor(
    @ApplicationContext private val context: Context,
    private val connection: Provider<DefaultGlassesRepository>,
    private val log: DefaultEventLogRepository,
) : Responder, SessionWatcher {
    private val watching = AtomicBoolean(false)

    // The last state written and on which link, so an unchanged network is not sent again.
    @Volatile
    private var sent: Pair<DataXConnection, CompanionInternetState>? = null

    /** False keeps the Display off the phone's internet: it is told the phone is offline. */
    @Volatile
    var sharing = true
        set(value) {
            field = value
            push()
        }

    override suspend fun respond(message: DataXMessage, mux: DataXConnection) {
        if (message.info.messageType != MT_LISTEN) return
        val state = phoneInternet()
        log.add("Internet: the Display asked; the phone is ${if (state.connected) "online" else "offline"}" + if (state.metered) ", metered" else "")
        val bytes = state.toByteArray()
        mux.send(
            DataXConnection.mirror(message.info.channelId),
            bytes,
            messageType = MT_COMPANION_STATE
        )
        mux.sendOnService(SVC, MT_COMPANION_STATE, bytes)
        sent = mux to state
        watchNetwork()
    }

    /** On every link to a Display, opens the phone's channel and sends the state. */
    override fun start(scope: CoroutineScope) {
        scope.launch {
            connection.get().state.map { it.link == LinkState.READY && (it.buildInfo?.build).isDisplayBuild() }
                .distinctUntilChanged().filter { it }.collect {
                    log.add("Internet: telling the Display the phone is ${if (phoneInternet().connected) "online" else "offline"}")
                    push()
                    watchNetwork()
                }
        }
    }

    /** svc76, wearables_ping: a ping (type 1) is answered with a PingResult (type 2). */
    val ping = Responder { message, mux ->
        if (message.info.messageType != MT_PING || message.info.flags.isClosed) return@Responder
        val online = phoneInternet().connected
        mux.send(
            DataXConnection.mirror(message.info.channelId),
            pingResult { hasInternet = online }.toByteArray(),
            messageType = MT_PING_RESULT
        )
    }

    /** From the first question on, every change of the phone's network goes to the Display while it is connected. */
    private fun watchNetwork() {
        if (!watching.compareAndSet(false, true)) return
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return
        cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
            override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = push()
            override fun onLinkPropertiesChanged(network: Network, props: LinkProperties) = push()
            override fun onLost(network: Network) = push()
        })
    }

    private fun push() {
        val glasses = connection.get()
        if (glasses.state.value.link != LinkState.READY) return
        val state = phoneInternet()
        glasses.submit { mux ->
            val last = sent
            if (last != null && last.first === mux && last.second == state) return@submit
            mux.sendOnService(SVC, MT_COMPANION_STATE, state.toByteArray())
            sent = mux to state
        }
    }

    private fun phoneInternet(): CompanionInternetState {
        if (!sharing) return OFFLINE
        val cm = context.getSystemService(ConnectivityManager::class.java) ?: return OFFLINE
        val caps = cm.activeNetwork?.let { cm.getNetworkCapabilities(it) } ?: return OFFLINE
        return stateOf(
            online = caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            metered = !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED),
        )
    }

    companion object {
        const val SVC = 41108
        private const val MT_COMPANION_STATE = 3
        private const val MT_LISTEN = 6
        const val PING_SVC = 76
        private const val MT_PING = 1
        private const val MT_PING_RESULT = 2
        /**
         * The state as the Meta app sends it: online and metered from the network's capabilities, no DNS servers, and
         * no false values, which its message has no presence for.
         */
        fun stateOf(online: Boolean, metered: Boolean): CompanionInternetState = companionInternetState {
            if (online) connected = true
            if (metered) this.metered = true
        }

        // A lost network is offline and metered in the Meta app.
        private val OFFLINE = stateOf(online = false, metered = true)
    }
}
