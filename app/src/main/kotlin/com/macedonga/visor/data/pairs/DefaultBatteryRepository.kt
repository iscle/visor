package com.macedonga.visor.data.pairs

import android.app.AlarmManager
import android.content.Context
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.session.DataXConnection
import com.macedonga.visor.data.glasses.session.DataXMessage
import com.macedonga.visor.data.glasses.session.Responder
import com.macedonga.visor.data.log.DefaultEventLogRepository
import com.macedonga.visor.data.proto.meta.batteryhome.AdaptiveChargingAnswerType
import com.macedonga.visor.data.proto.meta.batteryhome.BatteryHomeResponse
import com.macedonga.visor.data.proto.meta.batteryhome.ChargingEventType
import com.macedonga.visor.data.proto.meta.batteryhome.MsgType
import com.macedonga.visor.data.proto.meta.batteryhome.adaptiveChargingAnswer
import com.macedonga.visor.data.proto.meta.batteryhome.batteryHomeRequest
import com.macedonga.visor.data.storage.Shelf
import com.macedonga.visor.data.storage.Stores
import com.macedonga.visor.di.CoroutineScopes
import com.macedonga.visor.domain.model.glasses.BATTERY_KEPT_MS
import com.macedonga.visor.domain.model.glasses.BatteryHistory
import com.macedonga.visor.domain.model.glasses.BatteryPoint
import com.macedonga.visor.domain.model.glasses.LinkState
import com.macedonga.visor.domain.model.glasses.history
import com.macedonga.visor.domain.model.glasses.wakeTime
import com.macedonga.visor.domain.repository.glasses.BatteryRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.time.Instant
import java.time.LocalTime
import java.time.ZoneId
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

/**
 * The battery over time. Visor notes each change itself, which works on any glasses; those with Meta's "battery home"
 * (svc69) also give the days they kept, the time away from the phone included.
 */
@Singleton
class DefaultBatteryRepository @Inject constructor(
    @ApplicationContext context: Context,
    private val connection: DefaultGlassesRepository,
    private val log: DefaultEventLogRepository,
    stores: Stores,
    scopes: CoroutineScopes,
) : BatteryRepository {
    private val scope = scopes.serialIo("Battery")
    private val kept = BatteryLog(File(context.filesDir, "battery"))
    private val alarms = context.getSystemService(AlarmManager::class.java)
    private val night = stores.part(Shelf.SETTINGS, "adaptive_charging", Night())

    private var serial: String? = null
    private var points: List<BatteryPoint> = emptyList()

    private val _history = MutableStateFlow(BatteryHistory())
    override val history: StateFlow<BatteryHistory> = _history.asStateFlow()

    private val _wakeAt = MutableStateFlow(night.value.wakeAt)
    override val wakeAt: StateFlow<Int?> = _wakeAt.asStateFlow()

    private val _adaptiveCharging = MutableStateFlow(night.value.adaptive)
    override val adaptiveCharging: StateFlow<Boolean> = _adaptiveCharging.asStateFlow()

    init {
        scope.launch {
            connection.pairSerial.collect { pair ->
                serial = pair
                points = pair?.let { kept.read(it, System.currentTimeMillis()) }.orEmpty()
                show()
            }
        }
        scope.launch {
            connection.state.map { s -> s.target?.serial to s.deviceState?.battery?.let { it.percent.toInt() to it.charging } }.distinctUntilChanged().collect { (pair, now) ->
                if (pair != null && now != null) note(pair, BatteryPoint(System.currentTimeMillis(), now.first, now.second))
            }
        }
        // The last percents take long: the time left is worked out again while nothing new is read.
        scope.launch {
            connection.state.map { it.deviceState?.battery?.charging == true }.distinctUntilChanged().collectLatest { charging ->
                while (charging) {
                    delay(AGAIN_MS)
                    show()
                }
            }
        }
        // Listening from here on, so an answer to the first ask is not missed.
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            connection.serviceData.collect { if (it.serviceId == SVC && it.messageType == MsgType.BATTERY_HOME_RESPONSE_VALUE) took(it.payload) }
        }
    }

    override fun refresh() {
        if (connection.state.value.link != LinkState.READY) return
        val ask = batteryHomeRequest { historyDurationMs = BATTERY_KEPT_MS }.toByteArray()
        connection.submit { it.sendOnService(SVC, MsgType.BATTERY_HOME_REQUEST_VALUE, ask) }
    }

    override fun setWakeAt(minute: Int?) {
        night.update { it.copy(wakeAt = minute) }
        _wakeAt.value = minute
    }

    override fun setAdaptiveCharging(on: Boolean) {
        night.update { it.copy(adaptive = on) }
        _adaptiveCharging.value = on
    }

    override fun forget(serial: String) {
        scope.launch {
            kept.forget(serial)
            if (serial == this@DefaultBatteryRepository.serial) {
                points = emptyList()
                show()
            }
        }
    }

    private fun note(pair: String, point: BatteryPoint) {
        // Another pair's reading goes to its file as it comes, at most a repeat after a reconnect.
        if (pair != serial) return kept.add(pair, point)
        if (points.lastOrNull()?.let { it.percent == point.percent && it.charging == point.charging } == true) return
        points = points.dropWhile { it.at < point.at - BATTERY_KEPT_MS } + point
        kept.add(pair, point)
        show()
    }

    private fun took(payload: ByteArray) {
        val pair = connection.state.value.target?.serial ?: return
        val theirs = runCatching { BatteryHomeResponse.parseFrom(payload).glassesBattery() }.getOrElse { e ->
            log.add("Battery: the glasses' history does not read: ${e.message}")
            return
        }
        // Empty when Meta keeps it off on these glasses.
        if (theirs.isEmpty()) return
        val now = System.currentTimeMillis()
        val merged = kept.merge(pair, theirs, now)
        log.add("Battery: ${theirs.size} readings from the glasses")
        if (pair == serial) {
            points = merged
            show()
        }
    }

    private fun show() {
        _history.value = points.history(System.currentTimeMillis())
    }

    /**
     * Adaptive charging (svc11038): overnight, the glasses ask when the day starts, hold the battery short of full, and
     * finish shortly before. The phone's next alarm answers, or the usual time. Turned off, the answer is DISABLED.
     */
    val adaptive = object : Responder {
        override suspend fun respond(message: DataXMessage, connection: DataXConnection) {
            if (message.info.messageType != ADAPTIVE_QUERY) return
            val now = System.currentTimeMillis()
            if (!_adaptiveCharging.value) {
                val off = adaptiveChargingAnswer { type = AdaptiveChargingAnswerType.ADAPTIVE_CHARGING_ANSWER_TYPE_DISABLED; phoneTimeMs = now }
                connection.send(DataXConnection.mirror(message.info.channelId), off.toByteArray(), messageType = ADAPTIVE_ANSWER)
                log.add("Battery: the glasses asked when to be full: adaptive charging is off")
                return
            }
            val wake = now.wakeTime(alarms.nextAlarmClock?.triggerTime, _wakeAt.value?.let { DefaultBatteryRepository.nextAt(it, now, ZoneId.systemDefault()) })
            val answer = adaptiveChargingAnswer {
                type = if (wake != null) AdaptiveChargingAnswerType.ADAPTIVE_CHARGING_ANSWER_TYPE_WAKE_TIME
                else AdaptiveChargingAnswerType.ADAPTIVE_CHARGING_ANSWER_TYPE_NOT_TONIGHT
                if (wake != null) wakeTimeMs = wake
                phoneTimeMs = now
            }
            connection.send(DataXConnection.mirror(message.info.channelId), answer.toByteArray(), messageType = ADAPTIVE_ANSWER)
            log.add("Battery: the glasses asked when to be full: ${wake?.let { Instant.ofEpochMilli(it) } ?: "not tonight"}")
        }
    }

    /** What the person set for the night. */
    @Serializable
    data class Night(val wakeAt: Int? = null, val adaptive: Boolean = true)

    companion object {
        const val SVC = 69
        const val ADAPTIVE_SVC = 11038
        private const val ADAPTIVE_QUERY = 1
        private const val ADAPTIVE_ANSWER = 2
        private const val AGAIN_MS = 60_000L

        /** The next time the clock shows [minute] of the day. */
        fun nextAt(minute: Int, now: Long, zone: ZoneId): Long {
            val time = LocalTime.of(minute / 60 % 24, minute % 60)
            val here = Instant.ofEpochMilli(now).atZone(zone)
            val today = here.toLocalDate().atTime(time).atZone(zone)
            return (if (today.isAfter(here)) today else here.toLocalDate().plusDays(1).atTime(time).atZone(zone)).toInstant().toEpochMilli()
        }
    }
}

/** The glasses' own history as readings: levels, with the charger going on and off in between. */
internal fun BatteryHomeResponse.glassesBattery(): List<BatteryPoint> {
    val events = this.events.eventsList.sortedBy { it.timestampMs }
    // Nothing says how the first levels were taken, unless the charger is taken off before it is put on.
    var charging = events.firstOrNull { it.hasChargingEvent() }?.chargingEvent?.type == ChargingEventType.CHARGING_END
    return events.mapNotNull { e ->
        // An event without a level is no reading of 0%.
        val percent = when {
            e.hasChargingEvent() -> {
                charging = e.chargingEvent.type == ChargingEventType.CHARGING_START
                e.chargingEvent.takeIf { it.hasLevelPercent() }?.levelPercent
            }
            e.hasLevelEvent() && e.levelEvent.hasLevelPercent() -> e.levelEvent.levelPercent
            else -> null
        } ?: return@mapNotNull null
        if (e.timestampMs > 0 && percent in 0..100) BatteryPoint(e.timestampMs, percent, charging) else null
    }
}

