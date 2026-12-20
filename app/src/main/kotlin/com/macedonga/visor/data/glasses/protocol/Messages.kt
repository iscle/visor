package com.macedonga.visor.data.glasses.protocol

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.linksetup.EndLinkSetup
import com.macedonga.visor.data.proto.linksetup.endLinkSetup
import java.nio.ByteBuffer
import java.util.UUID

/** The final handshake message, with the uuids checked. */
fun endLinkSetupOf(state: EndLinkSetup.State, streamUuid: ByteArray, linkUuid: ByteArray): EndLinkSetup {
    // The glasses drop the channel silently on a non-v4 uuid.
    require(LinkUuid.isValid(streamUuid) && LinkUuid.isValid(linkUuid)) { "EndLinkSetup uuids must be RFC 4122 v4" }
    return endLinkSetup {
        this.state = state
        this.streamUuid = streamUuid.toByteString()
        this.linkUuid = linkUuid.toByteString()
    }
}

/** The link uuid in a peer's EndLinkSetup, which its switch messages name this link by. */
fun linkUuidIn(payload: ByteArray): ByteArray? =
    runCatching { EndLinkSetup.parseFrom(payload).linkUuid.toByteArray() }.getOrNull()?.takeIf { it.size == 16 }

/**
 * svc10 switch messages. SwitchLink moves only the peer's
 * receiving side; SwitchTransportLink moves both: the glasses read the named link, flush the old one, answer with a
 * switch message of their own on the old link and send on the new one from then on.
 */
object LinkSwitch {
    const val SERVICE = 10
    const val SWITCH_LINK = 4117
    const val SWITCH_TRANSPORT_LINK = 4128

    /** GET_MANIFEST_VERSION, which the glasses always answer: a cheap sign of life. */
    const val GET_MANIFEST_VERSION = 4144
}

/** The 16-byte UUIDs EndLinkSetup carries, and the firmware check they have to pass. */
object LinkUuid {

    /** 16 bytes from [UUID.randomUUID], which is version 4 and variant 10xx by construction. */
    fun random(): ByteArray = UUID.randomUUID().toBytes()

    fun isValid(bytes: ByteArray): Boolean =
        bytes.size == 16 &&
            (bytes[6].toInt() and 0xF0) == 0x40 &&
            (bytes[8].toInt() and 0xC0) == 0x80
}

/** The uuid's 16 bytes, most significant first. */
fun UUID.toBytes(): ByteArray = ByteBuffer.allocate(16).putLong(mostSignificantBits).putLong(leastSignificantBits).array()

/** 16 bytes as a dashed uuid; any other length as hex. */
fun uuidText(raw: ByteArray): String {
    if (raw.size != 16) return raw.toHexString()
    val b = ByteBuffer.wrap(raw)
    return UUID(b.long, b.long).toString()
}
