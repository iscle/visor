package com.macedonga.visor.debug

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.SVC_STATUS
import com.macedonga.visor.data.glasses.connection.SnApp
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.miranda.ConfigureResponse
import com.macedonga.visor.data.proto.meta.miranda.SensorChannelSamples
import com.macedonga.visor.data.proto.meta.miranda.SensorDataBatch
import com.macedonga.visor.data.proto.meta.miranda.SubscribeStreamResponse
import com.macedonga.visor.data.proto.meta.miranda.cleanUpRequest
import com.macedonga.visor.data.proto.meta.miranda.configureRequest
import com.macedonga.visor.data.proto.meta.miranda.startRecordingRequest
import com.macedonga.visor.data.proto.meta.miranda.stopRecordingRequest
import com.macedonga.visor.data.proto.meta.miranda.streamChannelConfig
import com.macedonga.visor.data.proto.meta.miranda.subscribeStreamRequest
import com.macedonga.visor.data.proto.meta.miranda.unsubscribeStreamRequest
import java.util.concurrent.atomic.AtomicInteger
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Debug only: the glasses' motion from their data collection daemon, svc1027 (research dat1-firmware.md 2.4), with no
 * toolkit app. Starts the daemon with the svc28 SNIntent, subscribes to the motion channels the daemon may name, and
 * logs what it accepts and what comes back. Motion channels only.
 */
@Singleton
class MirandaProbe @Inject constructor(private val snApp: SnApp) {

    // The daemon's own names for its motion sources; its answer lists the ones it streams.
    val candidates = listOf(
        "imu_accelerometer",
        "imu_gyroscope",
        "accelerometer",
        "gyroscope",
        "accel",
        "gyro",
        "acc",
        "gyr",
        "imu",
        "imu_accel",
        "imu_gyro",
        "imu_default",
        "magnetometer",
        "mag",
        "heading",
    )

    // ConfigParser::parseConfigFromJson and parseSensorsConfig in the daemon: motion sensors only.
    // [extra] is more sensor entries, as JSON members, for trying the daemon's other sources.
    private fun config(periodUs: Int, rateHz: Int, extra: String) =
        "{\"session_info\":{\"session_id\":\"visor-motion\"},\"config\":{\"sensors\":{" +
                "\"accelerometer\":{\"enabled\":true,\"period_us\":$periodUs,\"use_sensor_manager\":true}," +
                "\"gyroscope\":{\"enabled\":true,\"period_us\":$periodUs,\"use_sensor_manager\":true}," +
                "\"magnetometer\":{\"enabled\":true,\"sampling_rate_hz\":$rateHz}," +
                "\"heading\":{\"enabled\":true,\"sampling_rate_hz\":$rateHz}" + (if (extra.isBlank()) "" else ",$extra") + "}}}"

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    private val batches = AtomicInteger()

    fun start(
        connection: DefaultGlassesRepository,
        rateHz: Int,
        channels: List<String>,
        log: DefaultEventLogRepository,
        extra: String = ""
    ): String {
        stop(connection, log, quiet = true)
        batches.set(0)
        job = scope.launch {
            launch {
                connection.serviceData.collect { event ->
                    if (event.serviceId != SERVICE && !(event.serviceId == SVC_STATUS && event.messageType == SnApp.MT_SNINTENT + 1)) return@collect
                    heard(event.serviceId, event.messageType, event.payload, log)
                }
            }
            connection.submit {
                it.sendOnService(
                    SVC_STATUS,
                    SnApp.MT_SNINTENT,
                    snApp.intent(START)
                )
            }
            log.add("Miranda: asked the glasses to start data collection")
            delay(2_500)
            val json = config(1_000_000 / rateHz.coerceAtLeast(1), rateHz, extra)
            connection.submit {
                it.sendOnService(SERVICE, CONFIGURE, configureRequest {
                    requestId = "visor-config"
                    this.configString = json
                }.toByteArray())
            }
            log.add("Miranda: configured $json")
            delay(1_500)
            // Recording first: the subscribe wires the running sensors to the stream.
            connection.submit {
                it.sendOnService(
                    SERVICE,
                    START_RECORDING,
                    startRecordingRequest { requestId = "visor-recording" }.toByteArray()
                )
            }
            log.add("Miranda: started recording")
            delay(1_500)
            val request = subscribeStreamRequest {
                requestId = "visor-motion"
                for (id in channels) this.channels += streamChannelConfig {
                    channelId = id; this.targetRateHz = rateHz
                }
                batchIntervalMs = 100
            }.toByteArray()
            connection.submit { it.sendOnService(SERVICE, SUBSCRIBE, request) }
            log.add("Miranda: subscribed to ${channels.joinToString()} at $rateHz Hz")
        }
        return "starting; LOG for what the glasses answer"
    }

    fun stop(connection: DefaultGlassesRepository, log: DefaultEventLogRepository, quiet: Boolean = false): String {
        if (job == null) return "not running"
        job?.cancel()
        job = null
        val request = unsubscribeStreamRequest {
            requestId = "visor-motion-stop"
            channelIds += candidates
        }.toByteArray()
        // Unsubscribe, stop recording, delete what the daemon kept on the glasses, then stop the daemon.
        scope.launch {
            connection.submit { it.sendOnService(SERVICE, UNSUBSCRIBE, request) }
            connection.submit {
                it.sendOnService(
                    SERVICE,
                    STOP_RECORDING,
                    stopRecordingRequest { requestId = "visor-recording-stop" }.toByteArray()
                )
            }
            delay(1_500)
            connection.submit {
                it.sendOnService(
                    SERVICE,
                    CLEANUP,
                    cleanUpRequest { requestId = "visor-cleanup" }.toByteArray()
                )
            }
            delay(1_000)
            connection.submit {
                it.sendOnService(
                    SVC_STATUS,
                    SnApp.MT_SNINTENT,
                    snApp.intent(STOP)
                )
            }
        }
        if (!quiet) log.add("Miranda: unsubscribed and stopped data collection after ${batches.get()} batches")
        return "stopped after ${batches.get()} batches"
    }

    private fun heard(service: Int, type: Int, payload: ByteArray, log: DefaultEventLogRepository) {
        if (service == SVC_STATUS) return log.add("Miranda: svc28 answered the intent: ${payload.toHexString()}")
        when (type) {
            CONFIGURED -> {
                val r = ConfigureResponse.parseFrom(payload)
                log.add(
                    "Miranda: configure answered success=${r.success} \"${r.responseMessage}\" ${
                        payload.take(
                            80
                        ).toByteArray().toHexString()
                    }"
                )
            }

            SUBSCRIBED -> {
                val r = SubscribeStreamResponse.parseFrom(payload)
                log.add("Miranda: subscribe answered success=${r.success} \"${r.responseMessage}\" channels ${r.subscribedChannelsList}")
            }

            BATCH -> {
                val n = batches.incrementAndGet()
                if (n <= 3 || n % 50 == 0) {
                    val parts = SensorDataBatch.parseFrom(payload).channelsList.map(::describe)
                    log.add("Miranda: batch $n: ${parts.joinToString("; ")}")
                }
            }

            else -> log.add(
                "Miranda: svc1027 type $type ${
                    payload.take(120).toByteArray().toHexString()
                }"
            )
        }
    }

    // One channel's samples: its id, how many, and the first one.
    private fun describe(c: SensorChannelSamples): String =
        "${c.channelId} x${c.valuesPerSample}, ${c.valuesCount} values, ${c.timestampsMsCount} stamps, first ${
            c.valuesList.take(
                c.valuesPerSample.coerceAtLeast(1)
            )
        }"
}

private const val SERVICE = 1027
private const val START_RECORDING = 1
private const val STOP_RECORDING = 3
private const val CLEANUP = 5
private const val CONFIGURE = 7
private const val CONFIGURED = 8
private const val SUBSCRIBE = 30
private const val SUBSCRIBED = 31
private const val BATCH = 32
private const val UNSUBSCRIBE = 33
private const val START = "action.miranda_data_collection_start"
private const val STOP = "action.miranda_data_collection_stop"
