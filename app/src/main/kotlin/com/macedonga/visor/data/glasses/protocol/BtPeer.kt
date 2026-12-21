package com.macedonga.visor.data.glasses.protocol

import javax.inject.Inject
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.meta.btpeerconnection.ActiveLink.Link
import com.macedonga.visor.data.proto.meta.btpeerconnection.BleAddr
import com.macedonga.visor.data.proto.meta.btpeerconnection.BlePairingInfo
import com.macedonga.visor.data.proto.meta.btpeerconnection.connect
import com.macedonga.visor.data.proto.meta.btpeerconnection.disconnect
import com.macedonga.visor.data.proto.meta.btpeerconnection.enablePairingMode
import com.macedonga.visor.data.proto.meta.btpeerconnection.pair
import com.macedonga.visor.data.proto.meta.btpeerconnection.setPreferredLink
import com.macedonga.visor.data.proto.meta.btpeerconnection.topologyEvent
import java.util.UUID

/** svc41109, bt_peer_connection, on a channel the phone opens on the Display and on the band. */
class BtPeer @Inject constructor() {
    companion object {
        const val SERVICE = 41109

        const val GET_BLE_PAIRING_INFO = 1
        const val BLE_PAIRING_INFO = 2
        const val ENABLE_PAIRING_MODE = 3
        const val PAIRING_MODE_READY = 4
        const val PAIR = 5
        const val PAIRING_EVENT = 6
        const val CONNECT = 7
        const val CONNECTION_EVENT = 8
        const val DISCONNECT = 9
        const val ACTIVE_LINK = 11
        const val SET_PREFERRED_LINK = 12
        const val TOPOLOGY_EVENT = 13

        // A DataX error id on this service.
        const val ALREADY_PAIRED = 0xEF01

        const val JUST_WORKS = 0
        const val TOPOLOGY_SWITCHING = 0
        const val PAIRED = 0
        const val CONNECTED = 3
        const val DISCONNECTED = 5
        const val TOPOLOGY_START = 1
        const val TOPOLOGY_END = 2
        const val TOPOLOGY_PAIR_AND_CONNECT = 1
        const val TOPOLOGY_CONNECT = 2
    }

    /** ENABLE_PAIRING_MODE: both addresses always go, empty or not. */
    fun enablePairingMode(peerIdentity: BleAddr, force: Boolean, peerRpa: BleAddr): ByteArray = enablePairingMode {
        peerIdentityAddr = peerIdentity
        if (force) useForce = true
        peerResolvablePrivateAddr = peerRpa
    }.toByteArray()

    /** PAIR, by JUST_WORKS, which goes unsaid. */
    fun pair(identity: BleAddr, advertising: BleAddr, keyHint: ByteArray): ByteArray = pair {
        bleIdentityAddr = identity
        bleAdvAddr = advertising
        peerKeyHint = keyHint.toByteString()
    }.toByteArray()

    fun connect(identity: BleAddr, keyHint: ByteArray): ByteArray = connect {
        bleIdentityAddr = identity
        peerKeyHint = keyHint.toByteString()
    }.toByteArray()

    fun disconnect(identity: BleAddr, keyHint: ByteArray): ByteArray = disconnect {
        bleIdentityAddr = identity
        peerKeyHint = keyHint.toByteString()
    }.toByteArray()

    fun setPreferredLink(link: Link, identity: BleAddr, keyHint: ByteArray): ByteArray = setPreferredLink {
        this.link = link
        peerIdentityAddr = identity
        peerKeyHint = keyHint.toByteString()
    }.toByteArray()

    /** TOPOLOGY_EVENT; an empty address or hint is left out. */
    fun topologyEvent(peerIdentity: BleAddr, keyHint: ByteArray, uuid: UUID, event: Int, type: Int): ByteArray = topologyEvent {
        if (peerIdentity != BleAddr.getDefaultInstance()) peerIdentityAddr = peerIdentity
        if (keyHint.isNotEmpty()) peerKeyHint = keyHint.toByteString()
        this.uuid = uuid.toBytes().toByteString()
        this.eventValue = event
        this.typeValue = type
    }.toByteArray()

    /** Whether [peer] is among the peers the side of [info] has paired. */
    fun lists(info: BlePairingInfo, peer: BleAddr): Boolean = info.pairedPeersList.any { sameAddress(it.peerIdentityAddr, peer) }

    /** Whether two name the same address, whatever type each gives. */
    fun sameAddress(a: BleAddr, b: BleAddr): Boolean = !a.addr.isEmpty && a.addr == b.addr
}
