package com.macedonga.visor.data.glasses.protocol

import javax.inject.Inject
import com.google.protobuf.ByteString
import com.google.protobuf.kotlin.toByteString
import com.macedonga.visor.data.proto.dat.CapabilityQuery
import com.macedonga.visor.data.proto.dat.DisplayClear
import com.macedonga.visor.data.proto.dat.DwaApiResponse
import com.macedonga.visor.data.proto.dat.DwaRequestBody
import com.macedonga.visor.data.proto.dat.MotionStop
import com.macedonga.visor.data.proto.dat.SpeechEventPayload
import com.macedonga.visor.data.proto.dat.SpeechResponsePayload
import com.macedonga.visor.data.proto.dat.SpeechStart
import com.macedonga.visor.data.proto.dat.SpeechStop
import com.macedonga.visor.data.proto.dat.VideoStop
import com.macedonga.visor.data.proto.dat.addCapability
import com.macedonga.visor.data.proto.dat.displayContent
import com.macedonga.visor.data.proto.dat.displayRequestPayload
import com.macedonga.visor.data.proto.dat.dwaFragment
import com.macedonga.visor.data.proto.dat.dwaRequest
import com.macedonga.visor.data.proto.dat.dwaRequestBody
import com.macedonga.visor.data.proto.dat.dwaRequestHeader
import com.macedonga.visor.data.proto.dat.inputRequestPayload
import com.macedonga.visor.data.proto.dat.inputStart
import com.macedonga.visor.data.proto.dat.motionRequestPayload
import com.macedonga.visor.data.proto.dat.motionStart
import com.macedonga.visor.data.proto.dat.removeCapability
import com.macedonga.visor.data.proto.dat.speechRequestPayload
import com.macedonga.visor.data.proto.dat.videoView
import com.macedonga.visor.data.proto.meta.coreux.session.proto.sessionStartRequest
import com.macedonga.visor.data.proto.meta.coreux.session.proto.sessionStopRequest

/**
 * Meta's device access toolkit, as a phone app speaks it on an app-scope link: the session on svc7009, then the
 * toolkit app on the glasses (com.meta.wearable.dat.developer in developer mode) on svc6500.
 */
class Dat @Inject constructor() {
    companion object {
        const val SESSION_SERVICE = 7009
        const val DWA_SERVICE = 6500

        // svc7009 message types.
        const val SESSION_START_REQUEST = 1
        const val SESSION_START_RESPONSE = 2
        const val SESSION_STOP_REQUEST = 3
        const val SESSION_STOP_RESPONSE = 4
        const val SESSION_STOP = 5
        const val SESSION_PAUSE = 6
        const val SESSION_RESUME = 7

        // SessionStartResponse status.
        const val START_OK = 0
        const val START_UNAUTHORIZED = 1
        const val START_DEVICE_UNAVAILABLE = 2
        const val START_SDK_TOO_OLD = 3

        // SessionStartResponse launch status of the toolkit app.
        const val DWA_LAUNCHED = 1
        const val DWA_NOT_REQUESTED = 2
        const val DWA_LAUNCH_FAILED = 4

        private const val PLATFORM_ANDROID = 2

        /** From the glasses, where the phone's is [SESSION_START_REQUEST]: a gesture they forward. */
        const val SESSION_INPUT = 1

        // SessionInput's source.
        const val INPUT_EMG = 1
        const val INPUT_CAPTOUCH = 2

        // svc6500 message types.
        const val REQUEST = 1
        const val RESPONSE = 2
        const val EVENT = 3

        // Capabilities.
        const val DISPLAY = 1
        const val STREAM = 2
        const val CAPTURE = 3
        const val SPEECH = 4
        const val IMU = 5
        const val INPUT = 6

        // DwaApiResponse status.
        const val STATUS_OK = 1
        const val STATUS_ERROR = 2
        const val STATUS_UNSUPPORTED = 3

        private const val PROTOCOL_VERSION = 1

        // A capability payload over this goes in pieces: fragments first, then the request with the last piece.
        private const val FRAGMENT_BYTES = 15_000

        const val VIDEO_STARTED = 1
        const val VIDEO_ENDED = 2
        const val VIDEO_STOPPED = 3
        const val VIDEO_ERROR = 4

        // The input capability's sources.
        const val NAV_TOUCHPAD = 1
        const val NAV_BAND = 2
        const val NAV_BAND_DRAG = 5

        private const val LEGACY_COMPLETION = -2

        /** The IMU's rates, in Hz, in the order of their enum: 5 Hz is 1. */
        val MOTION_RATES = listOf(5, 10, 15, 24, 30, 60)
    }

    /** Starts a session in developer mode, which names no toolkit app: the glasses run the developer one. */
    fun sessionStart(appId: String, sessionId: String, name: String, sdkVersion: String, usesDam: Boolean = true): ByteArray = sessionStartRequest {
        this.appId = appId
        this.sessionId = sessionId
        sessionName = name
        isDevMode = true
        if (usesDam) this.usesDam = true
        platformValue = PLATFORM_ANDROID
        this.sdkVersion = sdkVersion
    }.toByteArray()

    fun sessionStop(sessionId: String): ByteArray = sessionStopRequest { this.sessionId = sessionId; isDevMode = true }.toByteArray()

    fun capabilityQuery(): DwaRequestBody = dwaRequestBody { capabilityQuery = CapabilityQuery.getDefaultInstance() }

    fun addCapability(capability: Int): DwaRequestBody = dwaRequestBody { addCapability = addCapability { this.capability = capability } }

    fun removeCapability(capability: Int): DwaRequestBody = dwaRequestBody { removeCapability = removeCapability { this.capability = capability } }

    /** The DwaRequests, each one a type [REQUEST] message, that carry [payload], the capability's own request. */
    fun requests(messageId: String, capability: Int, payload: ByteArray, nowMs: Long): List<ByteArray> {
        val whole = payload.toByteString()
        // Where the last piece starts: an empty payload is a piece too.
        val last = maxOf(0, whole.size() - 1) / FRAGMENT_BYTES * FRAGMENT_BYTES
        val fragments = (0 until last step FRAGMENT_BYTES).map { at ->
            dwaRequest { fragment = dwaFragment { data = whole.substring(at, at + FRAGMENT_BYTES) } }.toByteArray()
        }
        return fragments + request(messageId, capability, dwaRequestBody { capabilityPayload = whole.substring(last) }, nowMs)
    }

    /** One DwaRequest, for a [body] made by [capabilityQuery], [addCapability] or [removeCapability]. */
    fun request(messageId: String, capability: Int, body: DwaRequestBody, nowMs: Long): ByteArray = dwaRequest {
        header = dwaRequestHeader {
            protocolVersion = PROTOCOL_VERSION
            this.messageId = messageId
            this.capability = capability
            timestampMs = nowMs
        }
        this.body = body
    }.toByteArray()

    // Each a capability's own request, for [requests].

    /** [bloks]: a gzipped layout. */
    fun displayContent(bloks: ByteArray): ByteArray = displayRequestPayload { displayContent = displayContent { payload = bloks.toByteString() } }.toByteArray()

    fun displayClear(): ByteArray = displayRequestPayload { displayClear = DisplayClear.getDefaultInstance() }.toByteArray()

    fun videoView(url: String): ByteArray = displayRequestPayload { videoView = videoView { uri = url } }.toByteArray()

    fun videoStop(): ByteArray = displayRequestPayload { videoStop = VideoStop.getDefaultInstance() }.toByteArray()

    // VideoPlaybackEvent types and errors.
    /** With [consumeBack], back is the app's. */
    fun inputStart(sources: List<Int>, consumeBack: Boolean): ByteArray = inputRequestPayload {
        inputStart = inputStart {
            this.sources += sources
            this.consumeBack = consumeBack
        }
    }.toByteArray()

    fun speechStart(): ByteArray = speechRequestPayload { speechStart = SpeechStart.getDefaultInstance() }.toByteArray()

    fun speechStop(): ByteArray = speechRequestPayload { speechStop = SpeechStop.getDefaultInstance() }.toByteArray()

    /** The language the answer to [speechStart] names. */
    fun speechLocale(response: DwaApiResponse): String? =
        SpeechResponsePayload.parseFrom(response.capabilityResponsePayload).speechStart.locale.ifEmpty { null }

    /**
     * One event of the speech capability: [text] for a transcription, [error] for an error, [done] when recognition ended.
     */
    class Speech(val text: String?, val final: Boolean, val confidence: Float, val error: String?, val done: Boolean)

    fun speech(eventPayload: ByteString): Speech? {
        val event = SpeechEventPayload.parseFrom(eventPayload).speechEvent
        return when {
            event.hasTranscription() -> event.transcription.let { Speech(it.text, it.isFinal, it.confidence, error = null, done = false) }
            event.hasError() && event.error.code != LEGACY_COMPLETION ->
                Speech(null, final = false, confidence = 0f, error = "${event.error.code}: ${event.error.message}", done = false)
            // Older firmware ends an utterance with error -2, as DAT reads it.
            event.hasError() || event.hasCompletion() -> Speech(null, final = false, confidence = 0f, error = null, done = true)
            else -> null
        }
    }

    fun motionStart(rateHz: Int): ByteArray {
        val rate = MOTION_RATES.indexOf(rateHz) + 1
        require(rate > 0) { "no IMU rate of $rateHz Hz" }
        return motionRequestPayload { motionStart = motionStart { samplingRate = rate } }.toByteArray()
    }

    fun motionStop(): ByteArray = motionRequestPayload { motionStop = MotionStop.getDefaultInstance() }.toByteArray()
}
