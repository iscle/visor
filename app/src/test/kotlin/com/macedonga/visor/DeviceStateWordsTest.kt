package com.macedonga.visor

import com.macedonga.visor.data.glasses.connection.decodeDeviceStatePush
import com.macedonga.visor.data.glasses.connection.decodeInputs
import com.macedonga.visor.data.proto.oculus.snappmanager.DeviceState as StateMessage
import com.macedonga.visor.domain.model.glasses.DeviceState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * The words svc28's enums become. Screens compare them and the kit hands the inputs to other apps, so they stay what they
 * were when Status.kt had a table of its own for each, whatever the proto's names; only AMBIENT (7) is new,
 * and the throttle reason, once a number.
 */
class DeviceStateWordsTest {
    private fun decode(build: StateMessage.Builder.() -> Unit): DeviceState =
        StateMessage.newBuilder().apply(build).build().toByteArray().decodeDeviceStatePush(display = false, base = null)

    private fun check(what: String, table: Map<Int, String>, read: (Int) -> String?) {
        for (n in NUMBERS) assertEquals("$what $n", table[n] ?: "UNKNOWN_$n", read(n))
    }

    @Test fun `each state reads as it always has`() {
        check("charge", CHARGE_STATE) { n -> decode { setBattery(StateMessage.BatteryState.newBuilder().setChargeValue(n)) }.battery?.chargeState }
        check("battery health", BATTERY_HEALTH) { n -> decode { setBattery(StateMessage.BatteryState.newBuilder().setHealthValue(n)) }.battery?.health }
        check("case health", BATTERY_HEALTH) { n -> decode { setCaseBattery(StateMessage.CaseBatteryState.newBuilder().setHealthValue(n)) }.caseBattery?.health }
        check("case platform", CASE_PLATFORM) { n -> decode { setCaseBattery(StateMessage.CaseBatteryState.newBuilder().setPlatformIdValue(n)) }.caseBattery?.platform }
        check("mount", MOUNT_STATE) { n -> decode { setMountValue(n) }.mount?.word }
        check("camera", CAMERA_STATE) { n -> decode { setCameraValue(n) }.camera?.word }
        check("hinge", HINGE) { n -> decode { setHingeValue(n) }.hinge?.word }
        check("thermal", THERMAL_HEALTH) { n -> decode { setThermal(StateMessage.ThermalState.newBuilder().setHealthValue(n)) }.thermal?.health }
        check("throttle reason", THROTTLE_REASON) { n -> decode { setThermal(StateMessage.ThermalState.newBuilder().setThrottleReason(n)) }.thermal?.throttleReason }
        check("volume", VOLUME_STREAM) { n -> decode { setVolume(StateMessage.VolumeState.newBuilder().setStreamValue(n)) }.volume?.stream }
        check("assistant", ASSISTANT_ATTENTION) { n -> decode { setAssistantState(StateMessage.AssistantState.newBuilder().setAssistantAttentionStateValue(n)) }.assistantAttention }
        check("band fit", BAND_FIT) { n -> decode { setEmgBandTightnessState(StateMessage.EmgBandTightnessState.newBuilder().setStateValue(n)) }.bandFit }
        check("band orientation", BAND_ORIENTATION) { n -> decode { setEmgBandOrientationState(StateMessage.EmgBandOrientationState.newBuilder().setStateValue(n)) }.bandOrientation?.word }
    }

    @Test fun `each touch and press reads as it always has, and an unknown one is none`() {
        fun inputs(build: StateMessage.Builder.() -> Unit) =
            StateMessage.newBuilder().apply(build).build().toByteArray().decodeInputs(messageType = 2006, display = false).map { it.source to it.action }
        for (n in NUMBERS) {
            assertEquals("captouch $n", listOfNotNull(CAPTOUCH[n]?.let { "captouch" to it }), inputs { setCaptouchStateValue(n) })
            assertEquals("capture $n", listOfNotNull(CAPTURE_BUTTON[n]?.let { "capture_button" to it }), inputs { setCaptureButtonValue(n) })
            assertEquals("action $n", listOfNotNull(ACTION_BUTTON[n]?.let { "action_button" to it }), inputs { setActionButtonValue(n) })
        }
    }

    private companion object {
        val NUMBERS = 0..260
        val THROTTLE_REASON = mapOf(0 to "UNAVAILABLE", 1 to "BATTERY", 2 to "HIGH_TEMPERATURE", 3 to "NONE")

    private val CHARGE_STATE = mapOf(0 to "NO_DATA", 1 to "CHARGING", 2 to "CHARGING_FULL", 3 to "CHARGING_LOW", 4 to "NOT_CHARGING")
    private val BATTERY_HEALTH = mapOf(0 to "UNKNOWN", 1 to "NORMAL", 2 to "WARNING", 3 to "CRITICAL", 4 to "SHUTDOWN", 5 to "EMERGENCY_SHUTDOWN")
    private val MOUNT_STATE = mapOf(0 to "NONE", 1 to "DON", 2 to "DOFF")
    private val CAMERA_STATE = mapOf(0 to "NO_STATE", 1 to "CAPTURE_PHOTO_STARTED", 2 to "CAPTURE_VIDEO_STARTED", 3 to "CAPTURE_COMPLETED", 4 to "CAPTURE_FAILED", 5 to "CAPTURE_READY", 6 to "CAMERA_FAILING", 7 to "CAPTURE_PREVIEW_STARTED", 8 to "CAPTURE_PREVIEW_PHOTO_STARTED", 9 to "CAPTURE_PREVIEW_VIDEO_STARTED", 10 to "CAPTURE_READY_PREVIEW_ON")
    private val HINGE = mapOf(0 to "UNKNOWN", 1 to "OPEN", 2 to "CLOSED")
    private val THERMAL_HEALTH = mapOf(0 to "UNKNOWN", 1 to "NORMAL", 2 to "LIGHT", 3 to "MODERATE", 4 to "SEVERE", 5 to "CRITICAL", 6 to "SHUTDOWN")
    private val VOLUME_STREAM = mapOf(0 to "UNKNOWN", 1 to "MEDIA", 2 to "TELEPHONY", 3 to "CURRENT")
    private val ASSISTANT_ATTENTION = mapOf(0 to "UNKNOWN", 1 to "IDLE", 2 to "WAKE", 3 to "LISTENING", 4 to "PROCESSING", 5 to "RESPONDING", 6 to "LONG_RUNNING_SESSION_ACTIVATED", 7 to "AMBIENT")
    private val CASE_PLATFORM = mapOf(0 to "UNKNOWN", 1 to "CABO", 2 to "LYNX", 3 to "BORA", 4 to "RIO", 5 to "BORACAY", 6 to "BATAN", 7 to "ORCA", 8 to "TIGERFISH", 9 to "BRANZINO", 10 to "BORA_ULC", 11 to "ORCA_ULC", 16 to "SHALE", 17 to "FUJI", 18 to "RAPTOR", 19 to "TOPAZ", 20 to "BLUEFIN", 21 to "BIGEYE", 253 to "COCOS")
    private val CAPTOUCH = mapOf(1 to "SINGLE_TAP", 2 to "DOUBLE_TAP", 3 to "TAP_HOLD", 4 to "SWIPE_BACKWARD", 5 to "SWIPE_FORWARD", 6 to "SLIDE_BACKWARD", 7 to "SLIDE_FORWARD", 8 to "TRIPLE_TAP", 9 to "PRESENCE_TOUCHED", 10 to "PRESENCE_CLEAR", 11 to "PALM_TAP", 12 to "PALM_HOLD")
    private val CAPTURE_BUTTON = mapOf(1 to "SHORT_PRESS_DOWN", 2 to "LONG_PRESS", 3 to "VERY_LONG_PRESS", 4 to "VERY_VERY_LONG_PRESS", 5 to "SHORT_PRESS_UP", 6 to "EXTREMELY_LONG_PRESS", 7 to "VERY_VERY_LONG_PRESS_UP", 8 to "DOUBLE_PRESS")
    private val ACTION_BUTTON = mapOf(1 to "SHORT_PRESS_DOWN", 2 to "SHORT_PRESS_UP", 3 to "LONG_PRESS_UP")
    private val BAND_FIT = mapOf(0 to "OFF", 1 to "LOOSE", 2 to "TIGHT", 3 to "UNKNOWN")
    private val BAND_ORIENTATION = mapOf(0 to "UNKNOWN", 1 to "INCONCLUSIVE", 2 to "CORRECT", 3 to "INCORRECT")
    }
}
