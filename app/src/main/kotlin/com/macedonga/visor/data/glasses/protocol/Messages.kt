package com.macedonga.visor.data.glasses.protocol

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.oculus.atc.EndLinkSetup
import com.macedonga.visor.data.proto.oculus.atc.endLinkSetup
import java.nio.ByteBuffer
import java.util.UUID

/** The final handshake message, with the uuids checked. */
fun EndLinkSetup.State.toEndLinkSetup(streamUuid: ByteArray, linkUuid: ByteArray): EndLinkSetup {
    // The glasses drop the channel silently on a non-v4 uuid.
    require(streamUuid.isLinkUuid() && linkUuid.isLinkUuid()) { "EndLinkSetup uuids must be RFC 4122 v4" }
    return endLinkSetup {
        // Meta's message has no presence: READY, the zero, is not sent.
        if (this@toEndLinkSetup != EndLinkSetup.State.READY) this.state = this@toEndLinkSetup
        this.uuid = streamUuid.toByteString()
        this.linkUuid = linkUuid.toByteString()
    }
}

/** The link uuid in a peer's EndLinkSetup, which its switch messages name this link by. */
fun ByteArray.linkUuid(): ByteArray? =
    runCatching { EndLinkSetup.parseFrom(this).linkUuid.toByteArray() }.getOrNull()?.takeIf { it.size == 16 }

/** The check the firmware puts EndLinkSetup's uuids to: 16 bytes, version 4, variant 10xx. */
fun ByteArray.isLinkUuid(): Boolean =
    size == 16 && (this[6].toInt() and 0xF0) == 0x40 && (this[8].toInt() and 0xC0) == 0x80

/** The uuid's 16 bytes, most significant first. [UUID.randomUUID]'s pass [isLinkUuid] by construction. */
fun UUID.toBytes(): ByteArray = ByteBuffer.allocate(16).putLong(mostSignificantBits).putLong(leastSignificantBits).array()

/** 16 bytes as a dashed uuid; any other length as hex. */
fun ByteArray.uuidText(): String {
    if (this.size != 16) return this.toHexString()
    val b = ByteBuffer.wrap(this)
    return UUID(b.long, b.long).toString()
}
