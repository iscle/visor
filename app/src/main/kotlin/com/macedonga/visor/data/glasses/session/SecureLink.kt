package com.macedonga.visor.data.glasses.session

import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.glasses.protocol.AuthenticationException
import com.macedonga.visor.data.glasses.protocol.EphemeralKeyPair
import com.macedonga.visor.data.glasses.protocol.Frame
import com.macedonga.visor.data.glasses.protocol.FrameCrypto
import com.macedonga.visor.data.glasses.protocol.FrameType
import com.macedonga.visor.data.glasses.protocol.HandshakeBinding
import com.macedonga.visor.data.glasses.protocol.LinkSetupMsgType
import com.macedonga.visor.data.glasses.protocol.MessageInfo
import com.macedonga.visor.data.glasses.protocol.ServiceId
import com.macedonga.visor.data.glasses.protocol.SessionKeys
import com.macedonga.visor.data.glasses.protocol.sharedSecret
import com.macedonga.visor.data.glasses.protocol.toBytes
import com.macedonga.visor.data.glasses.protocol.toEndLinkSetup
import com.macedonga.visor.data.glasses.transport.Transport
import com.macedonga.visor.data.proto.oculus.atc.EnableEncryption
import com.macedonga.visor.data.proto.oculus.atc.EndLinkSetup
import com.macedonga.visor.data.proto.oculus.atc.RequestEncryption
import com.macedonga.visor.data.proto.oculus.atc.enableEncryption
import com.macedonga.visor.data.proto.oculus.atc.requestEncryption
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.SecureRandom
import java.util.UUID
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/** RequestEncryption and EndLinkSetup ride the secure variant of channel 1, bit 15 set. */
internal const val LINK_SETUP_CHANNEL = 0x8001

/** The handshake did not complete. */
class HandshakeException(message: String) : Exception(message)

/**
 * SecureLink: the AirShield handshake plus the per-direction frame cipher. The cipher belongs to the session, not to
 * the transport: after a link switch both sides go on with the first link's cipher on the other link.
 */
class SecureLink(private val transport: Transport) {

    private val random = SecureRandom()

    private val txMutex = Mutex()

    private var txCrypto: FrameCrypto? = null
    private var rxCrypto: FrameCrypto? = null

    /** DATA frames that arrived during the handshake, handled after [open] returns. */
    private val pending = ArrayDeque<ByteArray>()

    /** Channel binding material for the svc36 exchange. Null until [open] succeeds. */
    var binding: HandshakeBinding? = null
        private set

    /** The code of the last skipped COMMAND frame. */
    var lastCommand: Int? = null
        private set

    /** What the glasses sent in the handshake, one line. Empty until [open] succeeds. */
    var handshake: String = ""
        private set

    /** The AirShield version of the peer's RequestEncryption; 0 until [open] succeeds. */
    var peerAirshieldVersion: Int = 0
        private set

    /**
     * Takes the frames of relay sub-streams (ids 1 to 63) whole, header byte included: they belong to a session the
     * peer runs with another device through this phone, which this link neither seals nor reads. Null drops them.
     */
    @Volatile
    var substreams: ((ByteArray) -> Unit)? = null

    /** DATA frames [open] queued; [receive] unseals these first. */
    private var handshakeQueued = 0

    /** DATA frames unsealed so far, numbered from 0. */
    private var unsealed = 0

    /** Run the AirShield handshake and install the per-direction frame ciphers. */
    suspend fun open() {
        val keyPair = EphemeralKeyPair.generate()
        val myPublic = keyPair.publicKey64
        val myChallenge = bytes(16)
        val mySeed = bytes(32)
        val myIv = bytes(16)
        // The per-direction random preamble seq, unsigned 32-bit.
        val mySeq = ByteBuffer.wrap(bytes(4)).order(ByteOrder.LITTLE_ENDIAN).int.toLong() and 0xFFFFFFFFL

        sendLinkSetup(
            LINK_SETUP_CHANNEL,
            LinkSetupMsgType.REQUEST_ENCRYPTION,
            requestEncryption {
                publicKey = myPublic.toByteString()
                challenge = myChallenge.toByteString()
                ellipticCurve = RequestEncryption.EllipticCurve.Secp256r1
                supportedParameters = OUR_PARAMETERS
                airshieldVersion = AIRSHIELD_VERSION
            }.toByteArray(),
        )
        // Send our EnableEncryption IMMEDIATELY.
        sendLinkSetup(
            ENABLE_CHANNEL,
            LinkSetupMsgType.ENABLE_ENCRYPTION,
            enableEncryption {
                publicKey = myPublic.toByteString()
                seed = mySeed.toByteString()
                iv = myIv.toByteString()
                base = mySeq.toInt()
                parameters = OUR_PARAMETERS
            }.toByteArray(),
        )

        var peerRequest: RequestEncryption? = null
        var peerEnable: EnableEncryption? = null
        for (attempt in 0 until HANDSHAKE_READS) {
            val sdu = transport.receive()
            if (sdu.isNotEmpty() &&
                (sdu[0].toInt() and Frame.TYPE_MASK) == FrameType.DATA.value
            ) {
                // An early encrypted frame. Handle it after open() returns.
                pending.addLast(sdu)
                continue
            }
            val info = MessageInfo.parse(sdu)
            val payload = sdu.copyOfRange(info.headerLen, sdu.size)
            when (info.messageType) {
                LinkSetupMsgType.REQUEST_ENCRYPTION.value ->
                    peerRequest = RequestEncryption.parseFrom(payload)

                LinkSetupMsgType.ENABLE_ENCRYPTION.value ->
                    peerEnable = EnableEncryption.parseFrom(payload)
            }
            if (peerRequest != null && peerEnable != null) break
        }

        handshakeQueued = pending.size
        val request = peerRequest
        val enable = peerEnable
        if (request == null || enable == null) {
            throw HandshakeException(
                "handshake: missing RequestEncryption / EnableEncryption from peer",
            )
        }
        // Only DATA and COMMAND frames follow, and a COMMAND shares DataX's bit 7: a relay's commands would unframe the link.
        transport.handshakeDone()

        val secret = keyPair.privateKey.sharedSecret(enable.publicKey.toByteArray())

        binding = HandshakeBinding(
            glChallenge = request.challenge.toByteArray(),
            mySeed = mySeed,
            glReqPub = request.publicKey.toByteArray(),
            myPub = myPublic,
        )

        // What both ends support is what the link uses: the band offers 27, no Multikey.
        val multikey = (OUR_PARAMETERS and request.supportedParameters and enable.parameters and SessionKeys.MULTIKEY) != 0
        // Keep exactly as measured: TX takes the peer's RequestEncryption challenge as nonce and
        // our seed.
        // The quirks of each peer message pick its direction's HKDF info and MAC word, as libairshield does (#80).
        val rxKeys = SessionKeys.deriveDirectionKeys(secret, myChallenge, enable.seed.toByteArray(), enable.iv.toByteArray(), multikey = multikey, quirks = enable.quirks)
        val txKeys = SessionKeys.deriveDirectionKeys(secret, request.challenge.toByteArray(), mySeed, myIv, multikey = multikey, quirks = request.quirks)
        rxCrypto = FrameCrypto(rxKeys, enable.base.toInt(), quirks = enable.quirks)
        txCrypto = FrameCrypto(txKeys, mySeq.toInt(), quirks = request.quirks)
        handshake = describe(request, enable, multikey)
        peerAirshieldVersion = request.airshieldVersion

        // EndLinkSetup is NOT sent here.
    }

    private fun describe(request: RequestEncryption, enable: EnableEncryption, multikey: Boolean): String {
        val requestParameters = if (request.hasSupportedParameters()) request.supportedParameters.toString() else "absent"
        val enableParameters = if (enable.hasParameters()) enable.parameters.toString() else "absent"
        return "peer RequestEncryption supportedParameters=$requestParameters ellipticCurve=${request.ellipticCurve} " +
            "quirks=${request.quirks} airshieldVersion=${request.airshieldVersion} keyHints=${request.keyHintCount}; " +
            "peer EnableEncryption parameters=$enableParameters quirks=${enable.quirks} base=${enable.base.toUInt()} " +
            "phasedLinkSetupSupported=${enable.phasedLinkSetupSupported} " +
            "supportedLinkSetupServices=${enable.supportedLinkSetupServices} " +
            "linkSwitchVersionSupported=${enable.linkSwitchVersionSupported}; " +
            "publicKeysEqual=${request.publicKey == enable.publicKey} multikey=$multikey " +
            "queuedDuringHandshake=$handshakeQueued"
    }

    /** The link uuid this side's EndLinkSetup gave the link: a switch to it names it. */
    val linkUuid: ByteArray = UUID.randomUUID().toBytes()

    /** Send EndLinkSetup as the first encrypted DATA frame: as the main link, or as one kept ready for a switch. */
    suspend fun finishLinkSetup(main: Boolean = true) {
        val state = if (main) EndLinkSetup.State.MAIN else EndLinkSetup.State.READY
        val body = state.toEndLinkSetup(streamUuid = UUID.randomUUID().toBytes(), linkUuid = linkUuid).toByteArray()
        val sdu = MessageInfo.header(
            channelId = LINK_SETUP_CHANNEL,
            dataLen = body.size,
            serviceId = null,
            messageType = LinkSetupMsgType.END_LINK_SETUP.value,
        ) + body
        sealAndSend(sdu)
    }

    suspend fun send(plaintext: ByteArray) = sealAndSend(plaintext)

    /** Send a relay sub-stream frame as it is, between whole messages of this link's own stream. */
    suspend fun sendRaw(sdu: ByteArray) {
        txMutex.withLock { withContext(NonCancellable) { txTransport.send(sdu) } }
    }

    // Where sealed frames go: this link's transport, or another link's after a switch.
    @Volatile
    private var txTransport: Transport = transport

    /** Send every later frame on [to], sealed under this link's cipher. */
    fun moveTx(to: Transport) {
        txTransport = to
    }

    /** The next frame on this link's own transport, those the handshake held back first. */
    suspend fun nextSdu(): ByteArray = pending.removeFirstOrNull() ?: transport.receive()

    /** The plaintext of [sdu] under this link's cipher, from whichever transport carried it; null for a COMMAND frame. */
    fun open(sdu: ByteArray): ByteArray? {
        val crypto = checkNotNull(rxCrypto) { "link not open" }
        val frame = Frame.unpack(sdu)
        if (frame.streamId != 0) {
            substreams?.invoke(sdu)
            return null
        }
        if (frame.type != FrameType.DATA.value) {
            lastCommand = frame.body.firstOrNull()?.toInt()?.and(0xFF)
            return null
        }
        return unseal(crypto, frame.streamId, frame.body)
    }

    /** The next DATA frame's plaintext on this link's own transport. */
    suspend fun receive(): ByteArray {
        while (true) open(nextSdu())?.let { return it }
    }

    /** Unseal the next DATA frame; a failed check names the frame and whether the handshake queued it. */
    private fun unseal(crypto: FrameCrypto, stream: Int, body: ByteArray): ByteArray {
        val index = unsealed++
        try {
            return crypto.unseal(body)
        } catch (error: AuthenticationException) {
            val origin = if (index < handshakeQueued) "queued during the handshake" else "after the handshake"
            throw AuthenticationException("${error.message} (frame $index, stream $stream, $origin)").apply { initCause(error) }
        }
    }

    /** A link setup message: a DataX message sent directly as the SDU, no AirShield byte. */
    private suspend fun sendLinkSetup(
        channelId: Int,
        messageType: LinkSetupMsgType,
        protobuf: ByteArray,
    ) {
        // The serviceId tag goes on the first message of the exchange only, per the capture.
        val serviceId =
            if (messageType == LinkSetupMsgType.REQUEST_ENCRYPTION) ServiceId.LINK_SETUP.value
            else null
        val sdu = MessageInfo.header(
            channelId = channelId,
            dataLen = protobuf.size,
            serviceId = serviceId,
            messageType = messageType.value,
        ) + protobuf
        txMutex.withLock { transport.send(sdu) }
    }

    /**
     * Seal and send under one lock, and without a cancellation point between them. A message longer than one frame
     * runs on into the next frames, as the glasses send theirs; the lock keeps another message out of the middle.
     */
    private suspend fun sealAndSend(plaintext: ByteArray) {
        // Nothing to send: sealed, it would be a whole block of pad.
        if (plaintext.isEmpty()) return
        txMutex.withLock {
            val crypto = checkNotNull(txCrypto) { "link not open" }
            withContext(NonCancellable) {
                var at = 0
                do {
                    var end = minOf(plaintext.size, at + FRAME_PLAINTEXT)
                    // As the glasses do: a last byte that would be taken for a pad goes in a frame of its own.
                    if (FrameCrypto.endsLikePad(plaintext.copyOfRange(at, end))) end--
                    // Frame.pack adds the 0x40 type byte: [0x40][8B tag][1B blockCount][ct].
                    txTransport.send(Frame.pack(FrameType.DATA, 0, crypto.seal(plaintext.copyOfRange(at, end))))
                    at = end
                } while (at < plaintext.size)
            }
        }
    }

    private fun bytes(n: Int) = ByteArray(n).also(random::nextBytes)

    private companion object {
        const val ENABLE_CHANNEL = 0x0001

        /** How many frames [open] will read while waiting for the peer's two messages. */
        const val HANDSHAKE_READS = 8

        private const val AIRSHIELD_VERSION = 16

        /** The parameters this side's RequestEncryption and EnableEncryption announce. */
        const val OUR_PARAMETERS = 31

        /** The most one frame holds: 256 blocks, less the pad's one byte at least. */
        const val FRAME_PLAINTEXT = 256 * 16 - 1
    }
}