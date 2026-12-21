package com.macedonga.visor.entry

import android.companion.AssociationInfo
import android.companion.CompanionDeviceManager
import android.companion.CompanionDeviceService
import android.companion.DevicePresenceEvent
import androidx.annotation.RequiresApi
import com.macedonga.visor.data.identity.DefaultOwnedPairsRepository
import com.macedonga.visor.di.ApplicationScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Bound by the system when the associated glasses appear, so the connection starts even with Visor in the background.
 * Nothing is done when they disappear: the reconnect ladder handles that.
 */
@AndroidEntryPoint
class GlassesPresence : CompanionDeviceService() {

    @Inject lateinit var store: DefaultOwnedPairsRepository

    @Inject @ApplicationScope lateinit var scope: CoroutineScope

    @RequiresApi(36)
    override fun onDevicePresenceEvent(event: DevicePresenceEvent) {
        if (event.event != DevicePresenceEvent.EVENT_BLE_APPEARED && event.event != DevicePresenceEvent.EVENT_BT_CONNECTED) return
        val address = getSystemService(CompanionDeviceManager::class.java).myAssociations
            .firstOrNull { it.id == event.associationId }?.deviceMacAddress?.toString()
        appeared(address)
    }

    @RequiresApi(33)
    override fun onDeviceAppeared(associationInfo: AssociationInfo) = appeared(associationInfo.deviceMacAddress?.toString())

    // Before Android 13, the association is known by its address.
    @Suppress("OVERRIDE_DEPRECATION")
    override fun onDeviceAppeared(address: String) = appeared(address)

    /** Reaches the pair Visor is for when it is the one at [address]; another pair stays as it is. */
    private fun appeared(address: String?) {
        if (address == null) return
        // Off the main thread, where the system calls this.
        scope.launch {
            val current = withContext(Dispatchers.IO) { store.chosen() } ?: return@launch
            if (current.glassesAddress.equals(address, ignoreCase = true)) GlassesService.reconnect(this@GlassesPresence)
        }
    }
}
