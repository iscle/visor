package com.macedonga.visor.data.link

import android.content.Context
import com.macedonga.visor.data.glasses.connection.TransportFactory
import com.macedonga.visor.data.glasses.transport.BluetoothLeTransport
import com.macedonga.visor.data.glasses.transport.BluetoothRfcommTransport
import com.macedonga.visor.data.glasses.transport.DefaultLePresenceRepository
import com.macedonga.visor.data.glasses.transport.LeFirstTransport
import com.macedonga.visor.data.glasses.transport.TcpTransport
import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.data.glasses.transport.WireLog
import com.macedonga.visor.domain.model.glasses.GlassesLink
import kotlinx.coroutines.CoroutineDispatcher

/** Builds the byte pipe. */
class AndroidTransportFactory(
    private val context: Context,
    private val keeper: DefaultLePresenceRepository,
    private val wireLog: WireLog? = null,
    // Counts what the Wi-Fi link receives, so a stalled live view can tell a silent link from a lost parse.
    private val wifiMeter: WireLog? = null,
    private val kind: DefaultLinkKindRepository? = null,
    private val ioDispatcher: CoroutineDispatcher,
) : TransportFactory {

    // LE first, as the Meta app, so the session lives through their sleep; RFCOMM while there is no LE link.
    override fun create(link: GlassesLink): Transport = when (link) {
        is GlassesLink.Bluetooth -> LeFirstTransport(
            le = BluetoothLeTransport(context, link.address, wireLog, keeper, ioDispatcher = ioDispatcher),
            rfcomm = BluetoothRfcommTransport(
                context = context,
                address = link.address,
                wireLog = wireLog,
                ioDispatcher = ioDispatcher
            ),
            keeper = keeper,
            onLe = { kind?.set(it) },
        )

        is GlassesLink.Wifi -> TcpTransport(link.host, link.port, wifiMeter, link.sockets, ioDispatcher = ioDispatcher)
    }
}
