package com.macedonga.visor.data.glasses.connection

import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.proto.oculus.snappmanager.CompanionDeviceSubscriptions
import com.macedonga.visor.data.proto.oculus.snappmanager.DeviceState as StateMessage
import com.macedonga.visor.data.proto.oculus.snappmanager.DeviceState.CaseBatteryState
import com.macedonga.visor.data.proto.oculus.snappmanager.DeviceState.ThermalState.ThrottleReason
import com.macedonga.visor.data.proto.oculus.snappmanager.HNDeviceState
import com.macedonga.visor.data.proto.oculus.snappmanager.companionDeviceInit
import com.macedonga.visor.domain.model.glasses.BandOrientation
import com.macedonga.visor.domain.model.glasses.CameraState
import com.macedonga.visor.domain.model.glasses.CaseBattery
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.GlassesBattery
import com.macedonga.visor.domain.model.glasses.Hinge
import com.macedonga.visor.domain.model.glasses.Led
import com.macedonga.visor.domain.model.glasses.Mount
import com.macedonga.visor.domain.model.glasses.Storage
import com.macedonga.visor.domain.model.glasses.Thermal
import com.macedonga.visor.domain.model.glasses.Volume
import java.util.UUID

/** svc28, smartglasses_appmanager: device state pushes, and [SnApp]'s StartApp, StopApp and SNIntent. */
const val SVC_STATUS: Int = 28
const val MT_INIT: Int = 1000

/** Every svc28 type the Display knows. Any other non-zero type kills its system process (an NPE in the svc28 parser). */
val DISPLAY_STATUS_TYPES: Set<Int> = (
    listOf(0, 1000, 1001, 2100, 2101, 2300, 2301, 2600, 2601, 2603, 2700, 2800, 2801) +
        (2000..2045) + (2050..2052) + (2200..2207) + (2400..2402) + (2500..2503) + (2900..2903) + (3000..3002)
    ).toSet()

/** Every svc28 type that carries a DeviceState. 2005 is the snapshot; the rest name one field. */
private val DEVICE_STATE_TYPES: Set<Int> = (2005..2037).toSet() + (2039..2044)
private const val MT_DEVICE_STATE_START = 2005

private val CHARGING_STATES = setOf("CHARGING", "CHARGING_FULL", "CHARGING_LOW")

/**
 * A proto enum value by its own name, less [prefix], and a zero that names itself unknown as plain UNKNOWN: the words
 * Visor's screens and the kit have always used. A value this build does not know is UNKNOWN_[number].
 */
private fun Enum<*>.word(number: Int, prefix: String = ""): String {
    if (name == "UNRECOGNIZED") return "UNKNOWN_$number"
    val word = name.removePrefix(prefix)
    return if (number == 0 && word.startsWith("UNKNOWN")) "UNKNOWN" else word
}

fun Int.isDeviceStateType(): Boolean = this in DEVICE_STATE_TYPES

/** A touch of the touchpad or a press of a button: [source] `captouch`, `capture_button` or `action_button`. */
data class GlassesInput(val source: String, val action: String)

/**
 * The touches and presses one svc28 push carries, each an event of its own: the merged
 * [DeviceState] would hide a second tap like the first. The opening snapshot only repeats the last ones, so it has none.
 */
fun ByteArray.decodeInputs(messageType: Int, display: Boolean): List<GlassesInput> {
    if (messageType == MT_DEVICE_STATE_START) return emptyList()
    val state = deviceState(this, display)
    return listOfNotNull(
        if (state.hasCaptouchState()) input("captouch", state.captouchState, state.captouchStateValue) else null,
        if (state.hasCaptureButton()) input("capture_button", state.captureButton, state.captureButtonValue) else null,
        if (state.hasActionButton()) input("action_button", state.actionButton, state.actionButtonValue) else null,
    )
}

// The Meta app's CaptouchState, CaptureButtonState and ActionButtonState; the kit hands these words to other apps, so
// they keep Visor's spelling where the proto's differs (PRESENSE, ACTION_BUTTON_).
private fun input(source: String, state: Enum<*>, number: Int): GlassesInput? {
    if (number == 0 || state.name == "UNRECOGNIZED") return null
    return GlassesInput(source, state.name.removePrefix("ACTION_BUTTON_").replace("PRESENSE", "PRESENCE"))
}

// The Display sends it wrapped, and Meta's app unwraps it by device type.
private fun deviceState(payload: ByteArray, display: Boolean): StateMessage =
    if (display) HNDeviceState.parseFrom(payload).stateCommon else StateMessage.parseFrom(payload)

/** [base] with what a svc28 DeviceState message, full or partial, carries; from a [display] it comes wrapped. */
fun ByteArray.decodeDeviceStatePush(display: Boolean, base: DeviceState?): DeviceState =
    merge(base ?: DeviceState(), deviceState(this, display))

// The Meta app's when the scale is left out.
private const val DEFAULT_CASE_SCALE = 4
private const val EMG_CHARGING = 1

private fun decodeCase(c: CaseBatteryState): CaseBattery {
    val firmware = c.fwVersion.toStringUtf8()
    val scale = c.scale.takeIf { it != 0 } ?: DEFAULT_CASE_SCALE
    val known = c.level in 0..scale
    return CaseBattery(
        known = known, present = c.casePresent, level = c.level, scale = scale.toLong(),
        percent = if (known && scale == 100) c.level else null,
        charging = c.isCharging, health = c.health.word(c.healthValue),
        serial = c.serialNumber.toStringUtf8().ifEmpty { null },
        firmware = firmware.takeIf { it != "" && it != "0.0.0" },
        platform = c.platformId.word(c.platformIdValue, prefix = "CASE_PLATFORM_ID_"),
        incompatibleCharger = c.incompatibleChargerDetected, liquidDetected = c.caseLiquidDetected,
    )
}

private fun merge(base: DeviceState, push: StateMessage): DeviceState {
    var state = base

    if (push.hasBattery()) {
        val b = push.battery
        val charge = b.charge.word(b.chargeValue)
        state = state.copy(battery = GlassesBattery(
            percent = b.level.toLong(), charging = charge in CHARGING_STATES, chargeState = charge,
            health = b.health.word(b.healthValue),
            volts = b.voltage / 1000.0, temperatureC = b.temperature / 1000.0,
        ))
    }
    if (push.hasCaseBattery()) state = state.copy(caseBattery = decodeCase(push.caseBattery))
    if (push.hasCamera()) state = state.copy(camera = CameraState.of(push.camera.word(push.cameraValue)))
    if (push.hasHinge()) state = state.copy(hinge = Hinge.of(push.hinge.word(push.hingeValue)))
    if (push.hasLed()) {
        val led = push.led
        state = state.copy(led = Led(
            ledOk = led.ledOk, privacyLedOk = led.privacyLedOk,
            ledActive = led.ledActive, privacyLedActive = led.privacyLedActive,
        ))
    }
    if (push.hasMount()) state = state.copy(mount = Mount.of(push.mount.word(push.mountValue)))
    if (push.hasPower()) state = state.copy(deepSleepPending = push.power.deepSleepPending, inDeepSleep = push.power.inDeepSleep)
    if (push.hasThermal()) {
        val t = push.thermal
        state = state.copy(thermal = Thermal(
            health = t.health.word(t.healthValue), temperature = t.temperature.toLong(),
            throttling = t.thermalThrottlingOn, throttleReason = ThrottleReason.forNumber(t.throttleReason)?.name ?: "UNKNOWN_${t.throttleReason}",
        ))
    }
    if (push.hasIsStreamingActive()) state = state.copy(streamingActive = push.isStreamingActive)
    if (push.hasStorageDetails()) state = state.copy(storage = Storage(freeMb = push.storageDetails.freeStorageInMb, totalMb = push.storageDetails.totalStorageInMb))
    if (push.hasEmgBattery()) state = state.copy(bandBattery = push.emgBattery.level, bandCharging = push.emgBattery.chargeValue == EMG_CHARGING)
    if (push.hasEmgBandTightnessState()) state = state.copy(bandFit = push.emgBandTightnessState.let { it.state.word(it.stateValue, prefix = "BTS_") })
    if (push.hasEmgBandOrientationState()) state = state.copy(bandOrientation = push.emgBandOrientationState.let { BandOrientation.of(it.state.word(it.stateValue)) })
    if (push.hasVolume()) {
        val v = push.volume
        state = state.copy(volume = Volume(level = v.level.toLong(), percent = v.percentage.toLong(), stream = v.stream.word(v.streamValue)))
    }
    if (push.hasAssistantState()) state = state.copy(assistantAttention = push.assistantState.let { it.assistantAttentionState.word(it.assistantAttentionStateValue) })
    return state
}

/** Subscribes to the device state. */
private fun subscribePayload(): ByteArray = companionDeviceInit {
    subscriptions += CompanionDeviceSubscriptions.DEVICE_STATE
    interactionKey = UUID.randomUUID().toString()
}.toByteArray()

/**
 * Subscribe on [channel], or on a new one when null or no longer open for svc28, and return it. Every new channel is a
 * subscription of its own and gets every push again; asking again on the same one only brings a fresh snapshot.
 */
suspend fun DataXConnection.subscribeStatus(channel: Int?): Int {
    val payload = subscribePayload()
    // Only a channel's first frame carries the service tag.
    if (channel != null && this.localService(channel) == SVC_STATUS) {
        this.send(channel, payload, messageType = MT_INIT)
        return channel
    }
    val on = this.openChannel(SVC_STATUS)
    this.send(on, payload, messageType = MT_INIT, serviceId = SVC_STATUS)
    return on
}
