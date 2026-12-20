package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.devicestatus.CaseState
import com.macedonga.visor.data.proto.devicestatus.DeviceState as StateMessage
import com.macedonga.visor.data.proto.devicestatus.HNDeviceState
import com.macedonga.visor.data.proto.devicestatus.companionDeviceInit
import com.macedonga.visor.domain.model.glasses.Battery
import com.macedonga.visor.domain.model.glasses.CAMERA_PHOTO_STARTED
import com.macedonga.visor.domain.model.glasses.CAMERA_VIDEO_STARTED
import com.macedonga.visor.domain.model.glasses.CaseBattery
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.HINGE_CLOSED
import com.macedonga.visor.domain.model.glasses.Led
import com.macedonga.visor.domain.model.glasses.Storage
import com.macedonga.visor.domain.model.glasses.Thermal
import com.macedonga.visor.domain.model.glasses.Volume
import java.util.UUID

/** svc28, smartglasses_appmanager: device state pushes, and [SnApp]'s StartApp, StopApp and SNIntent. */
const val SVC_STATUS: Int = 28
const val MT_INIT: Int = 1000

private const val SUBSCRIPTION_DEVICE_STATE = 1

/** Every svc28 type the Display knows. Any other non-zero type kills its system process (an NPE in the svc28 parser). */
val DISPLAY_STATUS_TYPES: Set<Int> = (
    listOf(0, 1000, 1001, 2100, 2101, 2300, 2301, 2600, 2601, 2603, 2700, 2800, 2801) +
        (2000..2045) + (2050..2052) + (2200..2207) + (2400..2402) + (2500..2503) + (2900..2903) + (3000..3002)
    ).toSet()

/** Every svc28 type that carries a DeviceState. 2005 is the snapshot; the rest name one field. */
private val DEVICE_STATE_TYPES: Set<Int> = (2005..2037).toSet() + (2039..2044)
private const val MT_DEVICE_STATE_START = 2005

private val CHARGE_STATE: Map<Int, String> = mapOf(
    0 to "NO_DATA", 1 to "CHARGING", 2 to "CHARGING_FULL", 3 to "CHARGING_LOW", 4 to "NOT_CHARGING",
)
private val CHARGING_STATES = setOf("CHARGING", "CHARGING_FULL", "CHARGING_LOW")
private val BATTERY_HEALTH: Map<Int, String> = mapOf(
    0 to "UNKNOWN", 1 to "NORMAL", 2 to "WARNING", 3 to "CRITICAL", 4 to "SHUTDOWN",
    5 to "EMERGENCY_SHUTDOWN",
)
private val MOUNT_STATE: Map<Int, String> = mapOf(0 to "NONE", 1 to "DON", 2 to "DOFF")

private val CAMERA_STATE: Map<Int, String> = mapOf(
    0 to "NO_STATE", 1 to CAMERA_PHOTO_STARTED, 2 to CAMERA_VIDEO_STARTED,
    3 to "CAPTURE_COMPLETED", 4 to "CAPTURE_FAILED", 5 to "CAPTURE_READY", 6 to "CAMERA_FAILING",
    7 to "CAPTURE_PREVIEW_STARTED", 8 to "CAPTURE_PREVIEW_PHOTO_STARTED",
    9 to "CAPTURE_PREVIEW_VIDEO_STARTED", 10 to "CAPTURE_READY_PREVIEW_ON",
)
private val HINGE: Map<Int, String> = mapOf(0 to "UNKNOWN", 1 to "OPEN", 2 to HINGE_CLOSED)
private val THERMAL_HEALTH: Map<Int, String> = mapOf(
    0 to "UNKNOWN", 1 to "NORMAL", 2 to "LIGHT", 3 to "MODERATE", 4 to "SEVERE", 5 to "CRITICAL",
    6 to "SHUTDOWN",
)
private val VOLUME_STREAM: Map<Int, String> = mapOf(0 to "UNKNOWN", 1 to "MEDIA", 2 to "TELEPHONY", 3 to "CURRENT")
private val ASSISTANT_ATTENTION: Map<Int, String> = mapOf(
    0 to "UNKNOWN", 1 to "IDLE", 2 to "WAKE", 3 to "LISTENING", 4 to "PROCESSING", 5 to "RESPONDING",
    6 to "LONG_RUNNING_SESSION_ACTIVATED",
)
private val CASE_PLATFORM: Map<Int, String> = mapOf(
    0 to "UNKNOWN", 1 to "CABO", 2 to "LYNX", 3 to "BORA", 4 to "RIO", 5 to "BORACAY", 6 to "BATAN",
    7 to "ORCA", 8 to "TIGERFISH", 9 to "BRANZINO", 10 to "BORA_ULC", 11 to "ORCA_ULC", 16 to "SHALE",
    17 to "FUJI", 18 to "RAPTOR", 19 to "TOPAZ", 20 to "BLUEFIN", 21 to "BIGEYE", 253 to "COCOS",
)

private fun name(table: Map<Int, String>, value: Int): String = table[value] ?: "UNKNOWN_$value"

fun isDeviceStateType(messageType: Int): Boolean = messageType in DEVICE_STATE_TYPES

/** A touch of the touchpad or a press of a button: [source] `captouch`, `capture_button` or `action_button`. */
data class GlassesInput(val source: String, val action: String)

// The Meta app's CaptouchState, CaptureButtonState and ActionButtonState.
private val CAPTOUCH: Map<Int, String> = mapOf(
    1 to "SINGLE_TAP", 2 to "DOUBLE_TAP", 3 to "TAP_HOLD", 4 to "SWIPE_BACKWARD", 5 to "SWIPE_FORWARD",
    6 to "SLIDE_BACKWARD", 7 to "SLIDE_FORWARD", 8 to "TRIPLE_TAP", 9 to "PRESENCE_TOUCHED", 10 to "PRESENCE_CLEAR",
    11 to "PALM_TAP", 12 to "PALM_HOLD",
)
private val CAPTURE_BUTTON: Map<Int, String> = mapOf(
    1 to "SHORT_PRESS_DOWN", 2 to "LONG_PRESS", 3 to "VERY_LONG_PRESS", 4 to "VERY_VERY_LONG_PRESS",
    5 to "SHORT_PRESS_UP", 6 to "EXTREMELY_LONG_PRESS", 7 to "VERY_VERY_LONG_PRESS_UP", 8 to "DOUBLE_PRESS",
)
private val ACTION_BUTTON: Map<Int, String> = mapOf(1 to "SHORT_PRESS_DOWN", 2 to "SHORT_PRESS_UP", 3 to "LONG_PRESS_UP")

/**
 * The touches and presses one svc28 push carries, each an event of its own: the merged
 * [DeviceState] would hide a second tap like the first. The opening snapshot only repeats the last ones, so it has none.
 */
fun decodeInputs(messageType: Int, payload: ByteArray, display: Boolean): List<GlassesInput> {
    if (messageType == MT_DEVICE_STATE_START) return emptyList()
    val state = deviceState(payload, display)
    return listOfNotNull(
        if (state.hasCaptouch()) input("captouch", CAPTOUCH, state.captouch) else null,
        if (state.hasCaptureButton()) input("capture_button", CAPTURE_BUTTON, state.captureButton) else null,
        if (state.hasActionButton()) input("action_button", ACTION_BUTTON, state.actionButton) else null,
    )
}

private fun input(source: String, table: Map<Int, String>, value: Int): GlassesInput? = table[value]?.let { GlassesInput(source, it) }

// The Display sends it wrapped, and Meta's app unwraps it by device type.
private fun deviceState(payload: ByteArray, display: Boolean): StateMessage =
    if (display) HNDeviceState.parseFrom(payload).stateCommon else StateMessage.parseFrom(payload)

/** [base] with what a svc28 DeviceState message, full or partial, carries; from a [display] it comes wrapped. */
fun decodeDeviceStatePush(payload: ByteArray, display: Boolean, base: DeviceState?): DeviceState =
    merge(base ?: DeviceState(), deviceState(payload, display))

// The Meta app's when the scale is left out.
private const val DEFAULT_CASE_SCALE = 4L
private const val EMG_CHARGING = 1

private val BAND_FIT = mapOf(0 to "OFF", 1 to "LOOSE", 2 to "TIGHT", 3 to "UNKNOWN")
private val BAND_ORIENTATION = mapOf(0 to "UNKNOWN", 1 to "INCONCLUSIVE", 2 to "CORRECT", 3 to "INCORRECT")

private fun decodeCase(c: CaseState): CaseBattery {
    val scale = c.scale.takeIf { it != 0L } ?: DEFAULT_CASE_SCALE
    val known = c.level in 0L..scale
    return CaseBattery(
        known = known, present = c.present, level = c.level, scale = scale,
        percent = if (known && scale == 100L) c.level else null,
        charging = c.charging, health = name(BATTERY_HEALTH, c.batteryHealth),
        serial = c.serial.ifEmpty { null },
        firmware = if (c.firmware == "" || c.firmware == "0.0.0") null else c.firmware,
        platform = name(CASE_PLATFORM, c.platform),
        incompatibleCharger = c.incompatibleCharger, liquidDetected = c.liquidDetected,
    )
}

private fun merge(base: DeviceState, push: StateMessage): DeviceState {
    var state = base

    if (push.hasBattery()) {
        val b = push.battery
        val charge = name(CHARGE_STATE, b.chargeState)
        state = state.copy(battery = Battery(
            percent = b.percent, charging = charge in CHARGING_STATES, chargeState = charge,
            health = name(BATTERY_HEALTH, b.health),
            volts = b.millivolts / 1000.0, temperatureC = b.temperatureMillicelsius / 1000.0,
        ))
    }
    if (push.hasCase()) state = state.copy(case = decodeCase(push.case))
    if (push.hasCamera()) state = state.copy(camera = name(CAMERA_STATE, push.camera))
    if (push.hasHinge()) state = state.copy(hinge = name(HINGE, push.hinge))
    if (push.hasLed()) {
        val led = push.led
        state = state.copy(led = Led(
            ledOk = led.ledOk, privacyLedOk = led.privacyLedOk,
            ledActive = led.ledActive, privacyLedActive = led.privacyLedActive,
        ))
    }
    if (push.hasMount()) state = state.copy(mount = name(MOUNT_STATE, push.mount))
    if (push.hasDeepSleep()) state = state.copy(deepSleepPending = push.deepSleep.pending, inDeepSleep = push.deepSleep.inDeepSleep)
    if (push.hasThermal()) {
        val t = push.thermal
        state = state.copy(thermal = Thermal(
            health = name(THERMAL_HEALTH, t.health), temperature = t.temperature,
            throttling = t.throttling, throttleReason = t.throttleReason,
        ))
    }
    if (push.hasStreamingActive()) state = state.copy(streamingActive = push.streamingActive)
    if (push.hasStorage()) state = state.copy(storage = Storage(freeMb = push.storage.freeMb, totalMb = push.storage.totalMb))
    if (push.hasEmgBattery()) state = state.copy(bandBattery = push.emgBattery.level, bandCharging = push.emgBattery.charge == EMG_CHARGING)
    if (push.hasBandFit()) state = state.copy(bandFit = name(BAND_FIT, push.bandFit.fit))
    if (push.hasBandOrientation()) state = state.copy(bandOrientation = name(BAND_ORIENTATION, push.bandOrientation.orientation))
    if (push.hasVolume()) {
        val v = push.volume
        state = state.copy(volume = Volume(level = v.level, percent = v.percent, stream = name(VOLUME_STREAM, v.stream)))
    }
    if (push.hasAssistant()) state = state.copy(assistantAttention = name(ASSISTANT_ATTENTION, push.assistant.attention))
    return state
}

/** Subscribes to the device state. */
private fun subscribePayload(): ByteArray = companionDeviceInit {
    subscriptions += SUBSCRIPTION_DEVICE_STATE
    uuid = UUID.randomUUID().toString()
}.toByteArray()

/**
 * Subscribe on [channel], or on a new one when null or no longer open for svc28, and return it. Every new channel is a
 * subscription of its own and gets every push again; asking again on the same one only brings a fresh snapshot.
 */
suspend fun subscribeOn(connection: DataXConnection, channel: Int?): Int {
    val payload = subscribePayload()
    // Only a channel's first frame carries the service tag.
    if (channel != null && connection.localService(channel) == SVC_STATUS) {
        connection.send(channel, payload, messageType = MT_INIT)
        return channel
    }
    val on = connection.openChannel(SVC_STATUS)
    connection.send(on, payload, messageType = MT_INIT, serviceId = SVC_STATUS)
    return on
}
