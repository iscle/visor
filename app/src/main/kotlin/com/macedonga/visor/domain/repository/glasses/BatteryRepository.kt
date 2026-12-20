package com.macedonga.visor.domain.repository.glasses

import com.macedonga.visor.domain.model.glasses.BatteryHistory
import kotlinx.coroutines.flow.StateFlow

/** The selected pair's battery over the last week. */
interface BatteryRepository {
    val history: StateFlow<BatteryHistory>

    /** When the person usually gets up, in minutes of the day: for a night without an alarm. Null when not set. */
    val wakeAt: StateFlow<Int?>

    /** Ask the glasses for the history they keep themselves, which also has the time they were away from the phone. */
    fun refresh()
    fun setWakeAt(minute: Int?)

    /** A pair forgotten: its readings go too. */
    fun forget(serial: String)
}
