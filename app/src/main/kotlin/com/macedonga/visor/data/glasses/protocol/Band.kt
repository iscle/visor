package com.macedonga.visor.data.glasses.protocol

import com.macedonga.visor.data.proto.band.BatteryInfoReq
import com.macedonga.visor.data.proto.band.DeviceInfoReq
import com.macedonga.visor.data.proto.band.GestureEvent
import com.macedonga.visor.data.proto.band.OtaDeviceInfo
import com.macedonga.visor.data.proto.band.OtaDeviceInfoReq
import com.macedonga.visor.data.proto.band.RawImuSample
import com.macedonga.visor.data.proto.band.RpcRequestKt
import com.macedonga.visor.data.proto.band.StreamControlReqKt
import com.macedonga.visor.data.proto.band.configReq
import com.macedonga.visor.data.proto.band.gestureAckReq
import com.macedonga.visor.data.proto.band.hapticsReq
import com.macedonga.visor.data.proto.band.otaReq
import com.macedonga.visor.data.proto.band.rpcRequest
import com.macedonga.visor.data.proto.band.streamControlReq
import com.macedonga.visor.data.proto.band.vibrateReq
import com.macedonga.visor.domain.model.band.BandGesture
import com.macedonga.visor.domain.model.band.BandMotion
import java.nio.ByteOrder

/**
 * The Neural Band's RPC on svc52822. A request goes out as DataX type 0x0314, whose low byte is the band's REQUEST;
 * what the band sends carries its own type in the low byte.
 */
object Band {
    const val REQUEST_TYPE = 0x0314
    const val RESPONSE = 21
    const val STREAM_UPDATE = 22

    /** The answer's code when the band did what it was asked. */
    const val OK = 0

    /** The PSM the band's GATT names; the glasses' is 128. */
    const val PSM = 129

    fun batteryRequest(seq: Int): ByteArray = request(seq) { batteryInfo = BatteryInfoReq.getDefaultInstance() }

    /** The answer names the band's protocol version. */
    fun deviceInfoRequest(seq: Int): ByteArray = request(seq) { deviceInfo = DeviceInfoReq.getDefaultInstance() }

    /** The gestures on or off, as the Meta app asks: in both forms while the band's [protocol] is not known. */
    fun gestureStreams(seq: Int, on: Boolean, protocol: Int?): ByteArray = request(seq) {
        streamControl = streamControlReq {
            if (protocol == null || protocol < 2) enableGestures = on
            if (protocol == null || protocol >= 2) {
                for (type in GESTURE_STREAMS) streams[type] = on
                genericC50()
            }
        }
    }

    /**
     * The gestures and the wrist's motion in one StreamControlReq, so neither turns the other off. [motion] null leaves
     * the IMU out, as [gestureStreams] does.
     */
    fun streams(seq: Int, gestures: Boolean, motion: Boolean?, protocol: Int?): ByteArray {
        if (motion == null) return gestureStreams(seq, gestures, protocol)
        return request(seq) {
            streamControl = streamControlReq {
                if (protocol == null || protocol < 2) {
                    enableGestures = gestures
                    enableAcc = motion
                    enableGyro = motion
                    enableMag = motion
                    enableQuat = motion
                }
                if (protocol == null || protocol >= 2) {
                    for (type in GESTURE_STREAMS) streams[type] = gestures
                    for (type in MOTION_STREAMS) streams[type] = motion
                    genericC50()
                }
            }
        }
    }

    private fun StreamControlReqKt.Dsl.genericC50() {
        priority = PRIORITY_GENERIC_C50
        useCase = "GenericC50"
    }

    fun isMotion(type: Int): Boolean = type in MOTION_STREAMS

    /**
     * An IMU sample. The gyroscope and accelerometer come at 0.0012217305 rad/s and 0.0023928226 m/s² a step (the Meta
     * app's defaults, its C22926C9g), the magnetometer as the band reports it (scale 1).
     */
    fun motion(type: Int, payload: ByteArray): BandMotion {
        val sample = RawImuSample.parseFrom(payload)
        val channels = sample.channels.asReadOnlyByteBuffer().order(ByteOrder.LITTLE_ENDIAN)
        val values = when (type) {
            IMU_QUAT -> FloatArray(4) { channels.getFloat() }
            else -> {
                val scale = when (type) {
                    IMU_GYRO -> GYRO_RAD_S
                    IMU_ACCEL -> ACCEL_M_S2
                    else -> 1f
                }
                FloatArray(3) { channels.getShort() * scale }
            }
        }
        return BandMotion(type, sample.seq, sample.timestamp, values)
    }

    const val IMU_GYRO = 15
    const val IMU_ACCEL = 16
    const val IMU_MAG = 17
    const val IMU_QUAT = 18

    /** One per gesture. */
    fun gestureAck(seq: Int, gesture: Int): ByteArray = request(seq) {
        gestureAck = gestureAckReq {
            gestureSeq = gesture
            source = SOURCE_MWA_ANDROID
            topology = TOPOLOGY_DIRECT
        }
    }

    /** A buzz as the Display sends it, [amplitude] up to 255. */
    fun vibrate(seq: Int, millis: Long, amplitude: Int): ByteArray = request(seq) {
        haptics = hapticsReq {
            vibrate = vibrateReq {
                durationMs = millis
                this.amplitude = amplitude
            }
        }
    }

    /** Visor only reads the versions of the band's OTA service. */
    fun otaDeviceInfo(seq: Int): ByteArray = request(seq) { ota = otaReq { deviceInfo = OtaDeviceInfoReq.getDefaultInstance() } }

    /** The version of the firmware the band runs, or 0. */
    fun firmware(info: OtaDeviceInfo): Long = info.itemsList.lastOrNull { it.item == OTA_ITEM_FIRMWARE }?.version ?: 0

    fun isGesture(type: Int): Boolean = type == 13 || type in 60..200

    fun gesture(type: Int, payload: ByteArray): BandGesture {
        val g = GestureEvent.parseFrom(payload)
        return BandGesture(type, g.seq, g.finger, g.action, g.derivedAction)
    }

    /** With [leftHanded] it sets the wrist, without it reads the config. */
    fun configRequest(seq: Int, leftHanded: Boolean? = null): ByteArray =
        request(seq) { config = configReq { leftHanded?.let { this.leftHanded = it } } }

    private inline fun request(seq: Int, body: RpcRequestKt.Dsl.() -> Unit): ByteArray = rpcRequest {
        this.seq = seq
        body()
    }.toByteArray()

    // Every gesture stream the Meta app turns on: 60-70, 100-109, 150-156 and 200.
    private val GESTURE_STREAMS = (60..70) + (100..109) + (150..156) + 200
    private val MOTION_STREAMS = listOf(IMU_GYRO, IMU_ACCEL, IMU_MAG, IMU_QUAT)
    private const val GYRO_RAD_S = 0.0012217305f
    private const val ACCEL_M_S2 = 0.0023928226f
    private const val PRIORITY_GENERIC_C50 = 90
    private const val SOURCE_MWA_ANDROID = 2
    private const val TOPOLOGY_DIRECT = 0
    private const val OTA_ITEM_FIRMWARE = 0
}
