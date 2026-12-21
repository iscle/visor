package com.macedonga.visor.data.phone

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Handler
import android.os.HandlerThread
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.phoneimu.SensorReading
import com.macedonga.visor.data.proto.phoneimu.StartSensors
import com.macedonga.visor.data.proto.phoneimu.StopSensors
import com.macedonga.visor.data.proto.phoneimu.sensorData
import com.macedonga.visor.data.proto.phoneimu.sensorError
import com.macedonga.visor.data.proto.phoneimu.sensorReading
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.util.runSuspendCatching
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * svc41120, webapp_phone_imu: the phone's own motion sensors for the Display's web apps, which read them through the
 * Generic Sensor API with `sensorId: 'phone'` (the browser's NativePhoneImuBridge). The Display asks the wearer for each
 * site before it starts a sensor.
 */
@Singleton
class PhoneSensors @Inject constructor(
    @ApplicationContext private val context: Context,
    private val log: DefaultEventLogRepository,
    scopes: CoroutineScopes,
) : Responder {
    private val scope = scopes.io("Phone sensors") { log.add("Phone sensors: failed: $it") }
    private val feeds = ConcurrentHashMap<Int, Feed>()
    private val manager: SensorManager? = context.getSystemService(SensorManager::class.java)
    private val thread by lazy { HandlerThread("phone-sensors").apply { start() } }

    override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
        val channel = message.info.channelId
        if (message.info.flags.isClosed) {
            feeds.remove(channel)?.stop()
            return
        }
        when (message.info.messageType) {
            MT_START -> {
                val request =
                    runCatching { StartSensors.parseFrom(message.payload) }.getOrNull() ?: return
                val feed = feeds.getOrPut(channel) { Feed(connection, channel).also { it.watch() } }
                val hz = request.frequencyHz.coerceIn(MIN_HZ, MAX_HZ)
                request.sensorsList.forEach { feed.start(it, hz) }
            }

            MT_STOP -> {
                val request =
                    runCatching { StopSensors.parseFrom(message.payload) }.getOrNull() ?: return
                val feed = feeds[channel] ?: return
                request.sensorsList.forEach { feed.stop(it) }
                if (feed.idle) feeds.remove(channel, feed).also { feed.stop() }
            }

            else -> log.add("Phone sensors: type ${message.info.messageType} not served")
        }
    }

    override suspend fun closed(channelId: Int, connection: DataXConnection) {
        feeds.remove(channelId)?.stop()
    }

    // One channel's sensors; readings go out together every [FLUSH_MS] at most.
    private inner class Feed(private val mux: DataXConnection, private val channel: Int) {
        private val reply = DataXConnection.mirror(channel)
        private val listeners = ConcurrentHashMap<Int, SensorEventListener>()
        private val pending = ArrayList<SensorReading>()
        private var flusher: Job? = null
        private var linkWatch: Job? = null

        val idle: Boolean get() = listeners.isEmpty()

        // Channel ids repeat across links, so a feed ends with the link it came on.
        fun watch() {
            linkWatch = scope.launch {
                mux.awaitGone()
                if (feeds.remove(channel, this@Feed)) stop()
            }
            flusher = scope.launch {
                while (isActive) {
                    delay(FLUSH_MS)
                    val batch = synchronized(pending) { pending.toList().also { pending.clear() } }
                    if (batch.isNotEmpty()) {
                        val body = sensorData { readings += batch }
                        runSuspendCatching { mux.send(reply, body.toByteArray(), messageType = MT_DATA) }
                    }
                }
            }
        }

        fun start(sensor: Int, hz: Float) {
            stop(sensor)
            val type = ANDROID_TYPES[sensor]
            val hardware = type?.let { manager?.getDefaultSensor(it) }
            if (hardware == null) {
                val why = if (type == null) "unknown sensor $sensor" else "this phone has no ${
                    hardwareName(sensor)
                }"
                scope.launch {
                    val body = sensorError {
                        this.sensor = sensor
                        code = ERROR_SENSOR_UNAVAILABLE
                        message = why
                    }
                    runSuspendCatching { mux.send(reply, body.toByteArray(), messageType = MT_ERROR) }
                }
                log.add("Phone sensors: $why")
                return
            }
            // Phones deliver a little faster than asked: a reading slightly early beats every second one lost.
            val gapNs = (750_000_000L / hz).toLong()
            val listener = object : SensorEventListener {
                private var lastNs: Long? = null
                private val quaternion = FloatArray(4)

                override fun onSensorChanged(event: SensorEvent) {
                    lastNs?.let { if (event.timestamp - it < gapNs) return }
                    lastNs = event.timestamp
                    val reading = sensorReading {
                        this.sensor = sensor
                        timeMs = System.currentTimeMillis()
                        if (sensor == ORIENTATION) {
                            // [w, x, y, z] from the rotation vector.
                            SensorManager.getQuaternionFromVector(quaternion, event.values)
                            qw = quaternion[0]
                            qx = quaternion[1]
                            qy = quaternion[2]
                            qz = quaternion[3]
                        } else {
                            x = event.values[0]
                            y = event.values[1]
                            z = event.values[2]
                        }
                    }
                    synchronized(pending) {
                        if (pending.size < MAX_PENDING) pending += reading
                    }
                }

                override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit
            }
            manager?.registerListener(
                listener,
                hardware,
                (1_000_000 / hz).toInt(),
                Handler(thread.looper)
            )
            listeners[sensor] = listener
            log.add("Phone sensors: ${hardwareName(sensor)} for a web app at ${hz.toInt()} Hz")
        }

        fun stop(sensor: Int) {
            listeners.remove(sensor)?.let { manager?.unregisterListener(it) }
        }

        fun stop() {
            linkWatch?.cancel()
            flusher?.cancel()
            listeners.keys.toList().forEach(::stop)
        }
    }

    private fun hardwareName(sensor: Int) = NAMES[sensor] ?: "sensor $sensor"

    companion object {
        const val SVC = 41120
        private const val MT_START = 1
        private const val MT_STOP = 2
        private const val MT_DATA = 10
        private const val MT_ERROR = 11
        private const val ERROR_SENSOR_UNAVAILABLE = 2

        // The browser clamps the rate to 1 to 100 Hz.
        private const val MIN_HZ = 1f
        private const val MAX_HZ = 100f
        private const val FLUSH_MS = 30L
        private const val MAX_PENDING = 256
        private const val ORIENTATION = 5

        // The browser's sensor types: accelerometer, gyroscope, magnetometer, linear acceleration, gravity, absolute orientation.
        private val ANDROID_TYPES = mapOf(
            0 to Sensor.TYPE_ACCELEROMETER,
            1 to Sensor.TYPE_GYROSCOPE,
            2 to Sensor.TYPE_MAGNETIC_FIELD,
            3 to Sensor.TYPE_LINEAR_ACCELERATION,
            4 to Sensor.TYPE_GRAVITY,
            ORIENTATION to Sensor.TYPE_ROTATION_VECTOR,
        )
        private val NAMES = mapOf(
            0 to "accelerometer",
            1 to "gyroscope",
            2 to "magnetometer",
            3 to "linear acceleration",
            4 to "gravity sensor",
            ORIENTATION to "orientation sensor",
        )
    }
}
