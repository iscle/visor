package com.macedonga.visor.data.link

import android.os.Build
import com.macedonga.visor.data.glasses.connection.AwareHandshake
import com.macedonga.visor.data.glasses.connection.AwarePlan
import com.macedonga.visor.data.glasses.connection.AwareResult
import com.macedonga.visor.data.glasses.connection.AwareTimeouts
import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.preferences.WifiAwareChoice

/**
 * Wi-Fi Aware to the glasses, experimental: tried before Wi-Fi Direct only while the person has it on, and
 * anything short of a data path means Wi-Fi Direct as ever.
 */
class AwareLink(
    private val connection: DefaultGlassesRepository,
    private val choice: WifiAwareChoice,
    private val radios: AwareRadios,
    private val timeouts: AwareTimeouts = AwareTimeouts(),
) {
    val on: Boolean get() = choice.on.value

    /** One handshake, every step said through [note]. */
    suspend fun open(note: (String) -> Unit): AwareResult = AwareHandshake(connection, radios.create(note), note, timeouts).run(plan())

    private fun plan() = AwarePlan(
        serviceName = AwarePlan.SERVICE_NAME,
        port = AwarePlan.PORT,
        pairingName = PAIRING_NAME,
        modelName = Build.MODEL.orEmpty().ifBlank { "Android" },
        vendorName = Build.MANUFACTURER.orEmpty().ifBlank { "Android" },
    )

    private companion object {
        const val PAIRING_NAME = "Visor"
    }
}
