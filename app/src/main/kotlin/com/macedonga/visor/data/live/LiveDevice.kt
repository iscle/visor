package com.macedonga.visor.data.live

import com.macedonga.visor.data.glasses.connection.DefaultGlassesRepository
import com.macedonga.visor.data.glasses.connection.decodeDeviceStatePush
import com.macedonga.visor.domain.model.glasses.DeviceState
import com.macedonga.visor.domain.model.glasses.Hinge
import com.macedonga.visor.domain.model.glasses.isDisplayBuild
import com.macedonga.visor.domain.model.media.StreamHealth
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** The glasses' state while they stream: svc28's, from Bluetooth at the start and pushed over Wi-Fi after, and the stream's own health. */
@Singleton
class LiveDevice @Inject constructor(private val connection: DefaultGlassesRepository) {
    private val _device = MutableStateFlow<DeviceState?>(null)
    val device: StateFlow<DeviceState?> = _device.asStateFlow()

    /** Heat and battery as the stream itself reports them, for when svc28 says nothing over Wi-Fi. */
    private val _health = MutableStateFlow(StreamHealth())
    val health: StateFlow<StreamHealth> = _health.asStateFlow()

    /** The heat the quality pilot goes by: svc28's when there is one, else the stream's. */
    val thermal: String? get() = _device.value?.thermal?.health ?: _health.value.thermal

    /** A new stream: Bluetooth's state as it is now, and no health heard yet. */
    fun begin() {
        _device.value = connection.state.value.deviceState
        _health.value = StreamHealth()
    }

    /** A device state push on the Wi-Fi session, laid over what is known. */
    fun onPush(payload: ByteArray) = runCatching {
        val display = (connection.state.value.buildInfo?.build).isDisplayBuild()
        _device.update { payload.decodeDeviceStatePush(display, it ?: DeviceState()) }
    }

    fun onBattery(level: Int) = _health.update { it.copy(battery = level) }

    fun onThermal(words: String?) = _health.update { it.copy(thermal = words) }

    /** Charging folded means docked in the case, and there the glasses keep the camera off. Open, it is a cable. */
    fun inCase() = connection.state.value.deviceState?.let { it.battery?.charging == true && it.hinge != Hinge.Open } == true
}
